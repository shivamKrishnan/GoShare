package smbbridge

import (
	"context"
	"fmt"
	"net"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	log "github.com/sirupsen/logrus"
)

// mdnsServer announces and responds to mDNS queries for "_smb._tcp.local"
// so macOS Finder, iOS Files, VLC, and Kodi auto-discover the Android SMB server.
type mdnsServer struct {
	mu         sync.Mutex
	sendMu     sync.Mutex
	conn       *net.UDPConn
	cancel     context.CancelFunc
	ctx        context.Context
	serverName string
	port       int
	running    bool
}

func newMDNSServer() *mdnsServer {
	return &mdnsServer{}
}

// start begins listening on mDNS multicast 224.0.0.251:5353 with SO_REUSEPORT
// and performs initial startup announcements per RFC 6762.
func (m *mdnsServer) start(serverName string, port int) error {
	m.mu.Lock()
	defer m.mu.Unlock()

	if m.running {
		return nil
	}

	conn, err := listenMulticastWithReuse(5353)
	if err != nil {
		return fmt.Errorf("mDNS listen failed on 5353: %w", err)
	}

	joinMulticastGroup(conn, net.IPv4(224, 0, 0, 251))

	ctx, cancel := context.WithCancel(context.Background())
	m.conn = conn
	m.cancel = cancel
	m.ctx = ctx
	m.running = true

	cleanName := strings.TrimSpace(serverName)
	if cleanName == "" {
		cleanName = "Android-SMB"
	}
	m.serverName = cleanName
	m.port = port

	LogEvent(fmt.Sprintf("[VERBOSE] 📡 [mDNS] Service started on UDP 5353 for %q (host: %s.local, port %d)",
		cleanName, sanitizeMDNSHostname(cleanName), port))
	go m.serve(ctx, conn, cleanName, port)
	go m.announceBeacon(ctx, cleanName, port)

	return nil
}

func (m *mdnsServer) refreshNetwork() {
	m.mu.Lock()
	conn := m.conn
	ctx := m.ctx
	serverName := m.serverName
	port := m.port
	running := m.running
	m.mu.Unlock()

	if !running || conn == nil {
		return
	}
	joinMulticastGroup(conn, net.IPv4(224, 0, 0, 251))
	m.broadcastAnnouncement(serverName, port)
	if ctx != nil {
		go func() {
			select {
			case <-ctx.Done():
				return
			case <-time.After(1 * time.Second):
			}
			m.broadcastAnnouncement(serverName, port)
		}()
	}
}

func (m *mdnsServer) stop() {
	m.mu.Lock()
	if !m.running {
		m.mu.Unlock()
		return
	}
	conn := m.conn
	cancel := m.cancel
	serverName := m.serverName
	port := m.port
	m.conn = nil
	m.cancel = nil
	m.ctx = nil
	m.running = false
	m.mu.Unlock()

	// RFC 6762 Section 10.1: Broadcast Goodbye packet (TTL=0) on all LAN interfaces so peer caches flush immediately
	if conn != nil && serverName != "" {
		mcastDst := &net.UDPAddr{
			IP:   net.IPv4(224, 0, 0, 251),
			Port: 5353,
		}
		sendMulticastOnAllLAN(conn, &m.sendMu, mcastDst, func(ifaceIP net.IP) []byte {
			return buildMDNSResponse(serverName, ifaceIP, port, true)
		})
	}

	if cancel != nil {
		cancel()
	}
	if conn != nil {
		_ = conn.Close()
	}
	log.Infof("[mDNS] Service stopped cleanly")
}

// announceBeacon sends initial unsolicited startup announcements per RFC 6762 Section 8.3:
// "The Multicast DNS responder MUST send at least two unsolicited responses, one second apart."
// Hosts MUST NOT send periodic beacon loops; clients cache PTR/TXT for 4500s and A/SRV for 120s.
func (m *mdnsServer) announceBeacon(ctx context.Context, serverName string, port int) {
	m.broadcastAnnouncement(serverName, port)

	select {
	case <-ctx.Done():
		return
	case <-time.After(1 * time.Second):
	}
	m.broadcastAnnouncement(serverName, port)

	<-ctx.Done()
}

// broadcastAnnouncement sends multicast responses out of each active LAN interface (RFC 6762 compliant).
func (m *mdnsServer) broadcastAnnouncement(serverName string, port int) {
	m.mu.Lock()
	conn := m.conn
	m.mu.Unlock()
	if conn == nil {
		return
	}

	mcastDst := &net.UDPAddr{
		IP:   net.IPv4(224, 0, 0, 251),
		Port: 5353,
	}

	sendMulticastOnAllLAN(conn, &m.sendMu, mcastDst, func(ifaceIP net.IP) []byte {
		return buildMDNSResponse(serverName, ifaceIP, port, false)
	})
}

func (m *mdnsServer) serve(ctx context.Context, conn *net.UDPConn, serverName string, port int) {
	buf := make([]byte, 2048)
	mcastDst := &net.UDPAddr{
		IP:   net.IPv4(224, 0, 0, 251),
		Port: 5353,
	}

	for {
		select {
		case <-ctx.Done():
			return
		default:
		}

		nRead, remoteAddr, err := conn.ReadFromUDP(buf)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			continue
		}
		if remoteAddr == nil {
			continue
		}
		if !remoteAddr.IP.IsLoopback() && isLocalIP(remoteAddr.IP) {
			continue
		}

		respond, unicast := shouldRespondMDNS(buf[:nRead], serverName)
		if !respond {
			continue
		}

		localIP := getOutboundIPFor(remoteAddr.IP)
		if localIP == nil || localIP.To4() == nil {
			continue
		}

		resp := buildMDNSResponse(serverName, localIP.To4(), port, false)
		if len(resp) == 0 {
			continue
		}

		// RFC 6762 Section 5.4:
		// If QU (unicast response requested) or legacy non-5353 source port, send unicast directly.
		// Otherwise multicast response to 224.0.0.251:5353 across LAN interfaces.
		if unicast || remoteAddr.Port != 5353 {
			_, _ = conn.WriteToUDP(resp, remoteAddr)
		}
		if !unicast {
			sendMulticastOnAllLAN(conn, &m.sendMu, mcastDst, func(ifaceIP net.IP) []byte {
				return buildMDNSResponse(serverName, ifaceIP, port, false)
			})
		}

		// Debounce log event so repeated network queries don't flood the UI log
		if shouldLogDiscovery("mdns:"+remoteAddr.IP.String(), 60*time.Second) {
			LogEvent(fmt.Sprintf("[VERBOSE] 📡 [mDNS] Responded to discovery query from %s", remoteAddr.String()))
		}
	}
}

// shouldRespondMDNS parses an incoming UDP DNS packet and returns true ONLY for
// valid standard queries (QR=0, Opcode=0) asking about our SMB service or hostname.
// Dropping QR=1 responses prevents self-amplification multicast storms.
func shouldRespondMDNS(pkt []byte, serverName string) (respond bool, unicast bool) {
	flags, opcode, questions, ok := parseDNSQuestions(pkt)
	if !ok {
		return false, false
	}
	// CRITICAL: Ignore all DNS responses (QR=1) and non-standard opcodes
	if (flags&0x8000) != 0 || opcode != 0 {
		return false, false
	}
	if len(questions) == 0 {
		return false, false
	}

	instTarget := strings.ToLower(fmt.Sprintf("%s._smb._tcp.local", sanitizeDNSLabel(serverName, 63)))
	hostTarget := strings.ToLower(fmt.Sprintf("%s.local", sanitizeMDNSHostname(serverName)))

	for _, q := range questions {
		qclass := q.qclass & 0x7FFF
		if qclass != 1 && qclass != 255 { // IN (1) or ANY (255)
			continue
		}
		quRequested := (q.qclass & 0x8000) != 0

		matched := false
		switch q.nameLower {
		case "_services._dns-sd._udp.local", "_smb._tcp.local":
			if q.qtype == 12 || q.qtype == 255 { // PTR or ANY
				matched = true
			}
		case instTarget:
			if q.qtype == 33 || q.qtype == 16 || q.qtype == 255 { // SRV, TXT, or ANY
				matched = true
			}
		case hostTarget:
			if q.qtype == 1 || q.qtype == 255 { // A or ANY (ignore AAAA)
				matched = true
			}
		}

		if matched {
			respond = true
			if quRequested {
				unicast = true
			}
		}
	}
	return respond, unicast
}

// sanitizeDNSLabel cleans and truncates a DNS label to <= maxBytes (max 63 per RFC 1035).
func sanitizeDNSLabel(name string, maxBytes int) string {
	clean := strings.TrimSpace(strings.ReplaceAll(name, ".", "-"))
	if maxBytes <= 0 || maxBytes > 63 {
		maxBytes = 63
	}
	for len(clean) > maxBytes {
		_, size := utf8.DecodeLastRuneInString(clean)
		if size <= 0 {
			clean = clean[:maxBytes]
			break
		}
		clean = clean[:len(clean)-size]
	}
	clean = strings.TrimSpace(clean)
	if clean == "" {
		return "Android-SMB"
	}
	return clean
}

// sanitizeMDNSHostname creates a valid RFC 952/1123 .local hostname label from serverName.
func sanitizeMDNSHostname(name string) string {
	var b strings.Builder
	lastDash := false
	for _, r := range strings.TrimSpace(name) {
		switch {
		case (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9'):
			b.WriteRune(r)
			lastDash = false
		case r == '-' || r == '_' || r == ' ' || r == '.':
			if !lastDash && b.Len() > 0 {
				b.WriteByte('-')
				lastDash = true
			}
		}
		if b.Len() >= 63 {
			break
		}
	}
	out := strings.Trim(b.String(), "-")
	if out == "" {
		return "Android-SMB"
	}
	return out
}

// buildMDNSResponse constructs an RFC 6762 DNS-SD response.
// RFC 6762 Section 10 TTL rules:
// - Service records (PTR for _services, PTR for _smb, TXT metadata): 4,500 seconds (75 min).
// - Host-identifying records (SRV, A): 120 seconds (2 min).
// - If isGoodbye is true, all TTLs are set to 0 to flush peer caches immediately.
func buildMDNSResponse(serverName string, ip net.IP, port int, isGoodbye bool) []byte {
	ip4 := ip.To4()
	if ip4 == nil || port <= 0 || port > 65535 {
		return nil
	}

	instLabel := sanitizeDNSLabel(serverName, 63)
	hostLabel := sanitizeMDNSHostname(serverName)

	var p []byte

	// TTL definitions (4 bytes each)
	var ttlService []byte
	var ttlHost []byte
	if isGoodbye {
		ttlService = []byte{0x00, 0x00, 0x00, 0x00}
		ttlHost = []byte{0x00, 0x00, 0x00, 0x00}
	} else {
		// RFC 6762 Section 10: 4,500s (75 min) for shared service browsing PTR/TXT
		ttlService = []byte{0x00, 0x00, 0x11, 0x94}
		// RFC 6762 Section 10: 120s (2 min) for unique host/port records (SRV, A)
		ttlHost = []byte{0x00, 0x00, 0x00, 0x78}
	}

	// Transaction ID (0)
	p = append(p, 0x00, 0x00)
	// Flags: Standard query response, No error, Authoritative (0x8400)
	p = append(p, 0x84, 0x00)
	// Questions: 0
	p = append(p, 0x00, 0x00)
	// Answers: 5 (Services PTR, SMB PTR, SRV, TXT, A)
	p = append(p, 0x00, 0x05)
	// Authority RRs: 0
	p = append(p, 0x00, 0x00)
	// Additional RRs: 0
	p = append(p, 0x00, 0x00)

	// 1. DNS-SD Services PTR: _services._dns-sd._udp.local -> _smb._tcp.local (TTL: 4,500s)
	p = appendDNSName(p, "_services._dns-sd._udp.local")
	p = append(p, 0x00, 0x0c) // Type: PTR
	p = append(p, 0x00, 0x01) // Class: IN
	p = append(p, ttlService...)
	smbServiceType := "_smb._tcp.local"
	smbServiceBytes := encodeDNSName(smbServiceType)
	p = append(p, byte(len(smbServiceBytes)>>8), byte(len(smbServiceBytes)))
	p = append(p, smbServiceBytes...)

	// 2. PTR Record: _smb._tcp.local -> <ServerName>._smb._tcp.local (TTL: 4,500s)
	p = appendDNSName(p, "_smb._tcp.local")
	p = append(p, 0x00, 0x0c) // Type: PTR
	p = append(p, 0x00, 0x01) // Class: IN
	p = append(p, ttlService...)
	instName := fmt.Sprintf("%s._smb._tcp.local", instLabel)
	instNameBytes := encodeDNSName(instName)
	p = append(p, byte(len(instNameBytes)>>8), byte(len(instNameBytes)))
	p = append(p, instNameBytes...)

	// 3. SRV Record: <ServerName>._smb._tcp.local -> <Host>.local:port (TTL: 120s)
	p = appendDNSName(p, instName)
	p = append(p, 0x00, 0x21) // Type: SRV
	p = append(p, 0x80, 0x01) // Class: IN (cache flush)
	p = append(p, ttlHost...)
	hostName := fmt.Sprintf("%s.local", hostLabel)
	hostNameBytes := encodeDNSName(hostName)
	srvLen := 6 + len(hostNameBytes)
	p = append(p, byte(srvLen>>8), byte(srvLen))
	p = append(p, 0x00, 0x00)                // Priority: 0
	p = append(p, 0x00, 0x00)                // Weight: 0
	p = append(p, byte(port>>8), byte(port)) // Port
	p = append(p, hostNameBytes...)

	// 4. TXT Record: Minimal metadata (TTL: 4,500s)
	p = appendDNSName(p, instName)
	p = append(p, 0x00, 0x10) // Type: TXT
	p = append(p, 0x80, 0x01) // Class: IN (cache flush)
	p = append(p, ttlService...)
	txtBytes := []byte("\x08model=PC\x09txtvers=1")
	p = append(p, byte(len(txtBytes)>>8), byte(len(txtBytes)))
	p = append(p, txtBytes...)

	// 5. A Record: <Host>.local -> IPv4 (TTL: 120s)
	p = appendDNSName(p, hostName)
	p = append(p, 0x00, 0x01) // Type: A
	p = append(p, 0x80, 0x01) // Class: IN (cache flush)
	p = append(p, ttlHost...)
	p = append(p, 0x00, 0x04) // RDLENGTH: 4
	p = append(p, ip4[:4]...)

	return p
}

func appendDNSName(dst []byte, name string) []byte {
	return append(dst, encodeDNSName(name)...)
}

func encodeDNSName(name string) []byte {
	parts := strings.Split(strings.Trim(name, "."), ".")
	var out []byte
	for _, part := range parts {
		if len(part) == 0 {
			continue
		}
		if len(part) > 63 {
			part = part[:63]
		}
		out = append(out, byte(len(part)))
		out = append(out, part...)
	}
	out = append(out, 0x00)
	return out
}
