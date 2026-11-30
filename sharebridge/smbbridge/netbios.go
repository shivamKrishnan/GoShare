package smbbridge

import (
	"context"
	"fmt"
	"net"
	"strings"
	"sync"
	"time"

	log "github.com/sirupsen/logrus"
)

// netbiosServer listens for NetBIOS Name Service (NBNS) queries on UDP port 137
// and responds to broadcast and targeted queries when running in an environment with root
// or CAP_NET_BIND_SERVICE capabilities.
type netbiosServer struct {
	mu         sync.Mutex
	conn       *net.UDPConn
	cancel     context.CancelFunc
	ctx        context.Context
	serverName string
	running    bool
}

func newNetBIOSServer() *netbiosServer {
	return &netbiosServer{}
}

// start begins listening on port 137 with SO_REUSEPORT.
func (n *netbiosServer) start(serverName string, port int) error {
	n.mu.Lock()
	defer n.mu.Unlock()

	if n.running {
		return nil
	}

	conn, err := listenMulticastWithReuse(137)
	if err != nil {
		return fmt.Errorf("NetBIOS port 137 unavailable (requires root/CAP_NET_BIND_SERVICE): %w", err)
	}

	ctx, cancel := context.WithCancel(context.Background())
	n.conn = conn
	n.cancel = cancel
	n.ctx = ctx

	nameUpper := strings.ToUpper(strings.TrimSpace(serverName))
	if nameUpper == "" {
		nameUpper = "ANDROID-SMB"
	}
	if len(nameUpper) > 15 {
		nameUpper = nameUpper[:15]
	}
	n.serverName = nameUpper
	n.running = true

	log.Infof("[NetBIOS] Service active on UDP 137 for %q", nameUpper)
	go n.serve(ctx, conn, nameUpper)
	go n.announceBroadcast(ctx, conn, nameUpper)
	return nil
}

func (n *netbiosServer) stop() {
	n.mu.Lock()
	defer n.mu.Unlock()

	if !n.running {
		return
	}
	if n.cancel != nil {
		n.cancel()
		n.cancel = nil
	}
	if n.conn != nil {
		_ = n.conn.Close()
		n.conn = nil
	}
	n.ctx = nil
	n.running = false
}

func (n *netbiosServer) refreshNetwork() {
	n.mu.Lock()
	conn := n.conn
	ctx := n.ctx
	name := n.serverName
	running := n.running
	n.mu.Unlock()

	if !running || conn == nil || ctx == nil {
		return
	}
	go n.announceBroadcast(ctx, conn, name)
}

// announceBroadcast broadcasts NetBIOS Name Registration across LAN subnets
func (n *netbiosServer) announceBroadcast(ctx context.Context, conn *net.UDPConn, serverName string) {
	if conn == nil {
		return
	}
	lanIfaces := getLANInterfaces()
	if len(lanIfaces) == 0 {
		return
	}

	for i := 0; i < 2; i++ {
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Duration(i*500) * time.Millisecond):
		}
		for _, li := range lanIfaces {
			if len(li.ipNet.Mask) != 4 {
				continue
			}
			bcast := net.IP(make([]byte, 4))
			for j := 0; j < 4; j++ {
				bcast[j] = li.ip4[j] | ^li.ipNet.Mask[j]
			}
			pkt := buildNetBIOSRegistration(serverName, li.ip4)
			if len(pkt) == 0 {
				continue
			}
			dst := &net.UDPAddr{IP: bcast, Port: 137}
			_, _ = conn.WriteToUDP(pkt, dst)
		}
	}
}

func (n *netbiosServer) serve(ctx context.Context, conn *net.UDPConn, serverName string) {
	buf := make([]byte, 2048)
	encodedTarget := encodeNetBIOSName(serverName, 0x20) // 0x20 = File Server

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
		if remoteAddr == nil || nRead < 12 {
			continue
		}
		if !remoteAddr.IP.IsLoopback() && isLocalIP(remoteAddr.IP) {
			continue
		}

		transID := buf[0:2]
		flags := (int(buf[2]) << 8) | int(buf[3])
		opcode := (flags >> 11) & 0x1F
		qdCount := (int(buf[4]) << 8) | int(buf[5])

		// Ignore responses (QR=1) and non-query opcodes
		if (flags&0x8000) != 0 || opcode != 0 || qdCount == 0 {
			continue
		}

		if nRead < 13 || buf[12] != 0x20 || nRead < 12+1+32+1+4 {
			continue
		}

		qName := string(buf[13 : 13+32])
		if !strings.EqualFold(qName, encodedTarget) && !isWildcardQuery(qName) {
			continue
		}

		localIP := getOutboundIPFor(remoteAddr.IP)
		if localIP == nil {
			continue
		}
		ip4 := localIP.To4()
		if ip4 == nil {
			continue
		}

		resp := make([]byte, 12+1+32+1+2+2+4+2+6)
		copy(resp[0:2], transID)
		resp[2] = 0x85
		resp[3] = 0x00
		resp[4] = 0x00
		resp[5] = 0x00
		resp[6] = 0x00
		resp[7] = 0x01

		copy(resp[12:12+1+32+1], buf[12:12+1+32+1])
		off := 12 + 1 + 32 + 1

		resp[off] = 0x00
		resp[off+1] = 0x20
		resp[off+2] = 0x00
		resp[off+3] = 0x01
		resp[off+4] = 0x00
		resp[off+5] = 0x00
		resp[off+6] = 0x01
		resp[off+7] = 0x2C
		resp[off+8] = 0x00
		resp[off+9] = 0x06
		resp[off+10] = 0x00
		resp[off+11] = 0x00
		copy(resp[off+12:off+16], ip4[:4])

		_, _ = conn.WriteToUDP(resp, remoteAddr)
	}
}

func buildNetBIOSRegistration(serverName string, ip net.IP) []byte {
	ip4 := ip.To4()
	if ip4 == nil {
		return nil
	}
	encoded := encodeNetBIOSName(serverName, 0x20)
	pkt := make([]byte, 12+34+4+2+16)
	pkt[0] = 0x12
	pkt[1] = 0x34
	pkt[2] = 0x29 // Registration
	pkt[3] = 0x10
	pkt[4] = 0x00
	pkt[5] = 0x01 // 1 question
	pkt[6] = 0x00
	pkt[7] = 0x00
	pkt[8] = 0x00
	pkt[9] = 0x00
	pkt[10] = 0x00
	pkt[11] = 0x01 // 1 additional

	pkt[12] = 0x20
	copy(pkt[13:13+32], []byte(encoded))
	pkt[13+32] = 0x00
	off := 13 + 32 + 1
	pkt[off] = 0x00
	pkt[off+1] = 0x20
	pkt[off+2] = 0x00
	pkt[off+3] = 0x01

	off += 4
	pkt[off] = 0xC0
	pkt[off+1] = 0x0C
	off += 2
	pkt[off] = 0x00
	pkt[off+1] = 0x20
	pkt[off+2] = 0x00
	pkt[off+3] = 0x01
	pkt[off+4] = 0x00
	pkt[off+5] = 0x00
	pkt[off+6] = 0x01
	pkt[off+7] = 0x2C
	pkt[off+8] = 0x00
	pkt[off+9] = 0x06
	pkt[off+10] = 0x00
	pkt[off+11] = 0x00
	copy(pkt[off+12:off+16], ip4[:4])
	return pkt
}

func encodeNetBIOSName(name string, typeByte byte) string {
	var raw [16]byte
	for i := range raw {
		raw[i] = ' '
	}
	nameBytes := []byte(strings.ToUpper(name))
	for i := 0; i < len(nameBytes) && i < 15; i++ {
		raw[i] = nameBytes[i]
	}
	raw[15] = typeByte

	var encoded [32]byte
	for i := 0; i < 16; i++ {
		b := raw[i]
		encoded[2*i] = 'A' + ((b >> 4) & 0x0F)
		encoded[2*i+1] = 'A' + (b & 0x0F)
	}
	return string(encoded[:])
}

func isWildcardQuery(qName string) bool {
	return strings.HasPrefix(qName, "CK")
}
