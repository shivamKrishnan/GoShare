package smbbridge

import (
	"context"
	"crypto/rand"
	"encoding/binary"
	"fmt"
	"net"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"

	"golang.org/x/net/ipv4"
	"golang.org/x/sys/unix"
)

var (
	discoveryLogMu   sync.Mutex
	lastDiscoveryLog = make(map[string]time.Time)

	injectedLANMu sync.RWMutex
	injectedLANs  []lanInterface
)

// shouldLogDiscovery debounces repetitive discovery log events from the same peer/protocol
// so the UI log does not get flooded while clients stay connected.
func shouldLogDiscovery(key string, cooldown time.Duration) bool {
	discoveryLogMu.Lock()
	defer discoveryLogMu.Unlock()
	now := time.Now()
	// Periodic cleanup if map grows too large
	if len(lastDiscoveryLog) > 500 {
		for k, t := range lastDiscoveryLog {
			if now.Sub(t) > 5*time.Minute {
				delete(lastDiscoveryLog, k)
			}
		}
	}
	if last, ok := lastDiscoveryLog[key]; ok && now.Sub(last) < cooldown {
		return false
	}
	lastDiscoveryLog[key] = now
	return true
}

// lanInterface represents an active, non-virtual LAN/Wi-Fi/Hotspot IPv4 interface.
type lanInterface struct {
	iface net.Interface
	ipNet *net.IPNet
	ip4   net.IP
	score int
}

// SetLocalAddresses supplies LAN IPv4 addresses/CIDRs discovered by the host platform
// (e.g., Android ConnectivityManager LinkProperties), used when Go's net.Interfaces()
// is restricted by Android 11+ SELinux netlink rules.
// Format: comma/semicolon/newline-separated entries like "wlan0=192.168.1.13/24" or "192.168.1.13/24".
func SetLocalAddresses(addrsCsv string) {
	parsed := parseLocalAddressList(addrsCsv)
	injectedLANMu.Lock()
	injectedLANs = parsed
	injectedLANMu.Unlock()
}

func parseLocalAddressList(addrsCsv string) []lanInterface {
	var list []lanInterface
	seen := make(map[string]bool)

	fields := strings.FieldsFunc(addrsCsv, func(r rune) bool {
		return r == ',' || r == ';' || r == '\n' || r == '\r'
	})
	for _, raw := range fields {
		token := strings.TrimSpace(raw)
		if token == "" {
			continue
		}

		ifaceName := ""
		addrPart := token
		if eqIdx := strings.IndexByte(token, '='); eqIdx >= 0 {
			ifaceName = strings.TrimSpace(token[:eqIdx])
			addrPart = strings.TrimSpace(token[eqIdx+1:])
		}
		if ifaceName != "" && isExcludedInterfaceName(ifaceName) {
			continue
		}
		if addrPart == "" {
			continue
		}

		var ip net.IP
		var ipNet *net.IPNet
		if strings.Contains(addrPart, "/") {
			parsedIP, parsedNet, err := net.ParseCIDR(addrPart)
			if err != nil {
				continue
			}
			ip = parsedIP
			ipNet = parsedNet
		} else {
			ip = net.ParseIP(addrPart)
			if ip == nil {
				continue
			}
		}

		ip4 := ip.To4()
		if !isAllowedLANIPv4(ip4) {
			continue
		}
		if ipNet == nil || len(ipNet.Mask) != 4 {
			mask := net.CIDRMask(24, 32)
			ipNet = &net.IPNet{
				IP:   ip4.Mask(mask),
				Mask: mask,
			}
		}

		ipStr := ip4.String()
		if seen[ipStr] {
			continue
		}
		seen[ipStr] = true

		score := 90
		if ifaceName != "" {
			score = interfaceScore(ifaceName)
		}
		list = append(list, lanInterface{
			iface: net.Interface{Name: ifaceName},
			ipNet: ipNet,
			ip4:   ip4,
			score: score,
		})
	}
	return list
}

func isAllowedLANIPv4(ip4 net.IP) bool {
	if ip4 == nil || ip4.IsLoopback() || ip4.IsLinkLocalUnicast() || ip4.IsMulticast() || ip4.IsUnspecified() {
		return false
	}
	// Skip CGNAT 100.64.0.0/10 addresses commonly used by mobile carriers / Tailscale
	if ip4[0] == 100 && ip4[1] >= 64 && ip4[1] <= 127 {
		return false
	}
	return true
}

// isExcludedInterfaceName filters out cellular, VPN, tunnel, and virtual interfaces
// whose IPs must never be advertised on local Wi-Fi/Hotspot discovery.
func isExcludedInterfaceName(name string) bool {
	lower := strings.ToLower(strings.TrimSpace(name))
	if lower == "" {
		return true
	}
	excludedPrefixes := []string{
		"lo",
		"rmnet",
		"ccmni",
		"pdp",
		"wwan",
		"tun",
		"tap",
		"ppp",
		"dummy",
		"veth",
		"docker",
		"virbr",
		"sit",
		"ip6tnl",
		"ip_vti",
		"wg",
		"tailscale",
		"v4-",
		"clat",
		"ifb",
		"gre",
	}
	for _, prefix := range excludedPrefixes {
		if strings.HasPrefix(lower, prefix) {
			return true
		}
	}
	if strings.Contains(lower, "rmnet") || strings.Contains(lower, "ccmni") {
		return true
	}
	return false
}

func interfaceScore(name string) int {
	lower := strings.ToLower(strings.TrimSpace(name))
	switch {
	case strings.HasPrefix(lower, "wlan") ||
		strings.HasPrefix(lower, "ap") ||
		strings.HasPrefix(lower, "swlan") ||
		strings.HasPrefix(lower, "softap") ||
		strings.HasPrefix(lower, "wl"):
		return 100
	case strings.HasPrefix(lower, "eth") ||
		strings.HasPrefix(lower, "en") ||
		strings.HasPrefix(lower, "rndis") ||
		strings.HasPrefix(lower, "usb"):
		return 80
	default:
		return 50
	}
}

// getLANInterfaces returns active non-loopback, non-cellular, non-VPN IPv4 interfaces
// ordered with Wi-Fi / Hotspot / Ethernet interfaces first.
// Combines OS net.Interfaces() with platform-injected LAN addresses (needed on Android 11+ where
// SELinux blocks netlink RTM_GETLINK/RTM_GETADDR).
func getLANInterfaces() []lanInterface {
	var list []lanInterface
	seenIPs := make(map[string]bool)

	if ifaces, err := net.Interfaces(); err == nil {
		for _, ifi := range ifaces {
			if ifi.Flags&net.FlagUp == 0 || ifi.Flags&net.FlagLoopback != 0 {
				continue
			}
			if isExcludedInterfaceName(ifi.Name) {
				continue
			}
			addrs, err := ifi.Addrs()
			if err != nil {
				continue
			}
			score := interfaceScore(ifi.Name)
			for _, a := range addrs {
				ipNet, ok := a.(*net.IPNet)
				if !ok {
					continue
				}
				ip4 := ipNet.IP.To4()
				if !isAllowedLANIPv4(ip4) {
					continue
				}
				ipStr := ip4.String()
				seenIPs[ipStr] = true
				list = append(list, lanInterface{
					iface: ifi,
					ipNet: ipNet,
					ip4:   ip4,
					score: score,
				})
			}
		}
	}

	injectedLANMu.RLock()
	for _, inj := range injectedLANs {
		if inj.ip4 == nil {
			continue
		}
		if seenIPs[inj.ip4.String()] {
			continue
		}
		seenIPs[inj.ip4.String()] = true
		list = append(list, inj)
	}
	injectedLANMu.RUnlock()

	sort.SliceStable(list, func(i, j int) bool {
		if list[i].score != list[j].score {
			return list[i].score > list[j].score
		}
		return list[i].iface.Index < list[j].iface.Index
	})
	return list
}

// isLocalIP reports whether ip belongs to any network interface on this host.
func isLocalIP(ip net.IP) bool {
	if ip == nil {
		return false
	}
	if ip.IsLoopback() {
		return true
	}
	target4 := ip.To4()
	if ifaces, err := net.Interfaces(); err == nil {
		for _, ifi := range ifaces {
			addrs, err := ifi.Addrs()
			if err != nil {
				continue
			}
			for _, a := range addrs {
				ipNet, ok := a.(*net.IPNet)
				if !ok {
					continue
				}
				if target4 != nil {
					if a4 := ipNet.IP.To4(); a4 != nil && a4.Equal(target4) {
						return true
					}
				} else if ipNet.IP.Equal(ip) {
					return true
				}
			}
		}
	}
	if target4 != nil {
		for _, li := range getLANInterfaces() {
			if li.ip4 != nil && li.ip4.Equal(target4) {
				return true
			}
		}
	}
	return false
}

// listenMulticastWithReuse binds a UDP socket on 0.0.0.0:port with SO_REUSEADDR, SO_REUSEPORT,
// and SO_BROADCAST so multiple processes on Linux/Android can bind to discovery ports (5353, 3702, 5355, 137)
// simultaneously without "address already in use" errors.
func listenMulticastWithReuse(port int) (*net.UDPConn, error) {
	lc := net.ListenConfig{
		Control: func(network, address string, c syscall.RawConn) error {
			var opErr error
			err := c.Control(func(fd uintptr) {
				opErr = unix.SetsockoptInt(int(fd), unix.SOL_SOCKET, unix.SO_REUSEADDR, 1)
				if opErr == nil {
					_ = unix.SetsockoptInt(int(fd), unix.SOL_SOCKET, unix.SO_REUSEPORT, 1)
					_ = unix.SetsockoptInt(int(fd), unix.SOL_SOCKET, unix.SO_BROADCAST, 1)
				}
			})
			if err != nil {
				return err
			}
			return opErr
		},
	}

	packetConn, err := lc.ListenPacket(context.Background(), "udp4", fmt.Sprintf("0.0.0.0:%d", port))
	if err != nil {
		return nil, err
	}
	return packetConn.(*net.UDPConn), nil
}

// joinMulticastGroup joins 224.0.0.251, 239.255.255.250, or 224.0.0.252 across active LAN interfaces.
func joinMulticastGroup(conn *net.UDPConn, groupIP net.IP) {
	ip4 := groupIP.To4()
	if ip4 == nil || conn == nil {
		return
	}

	p := ipv4.NewPacketConn(conn)
	group := &net.UDPAddr{IP: ip4}

	lanIfaces := getLANInterfaces()
	joinedAny := false
	seenIfIdx := make(map[int]bool)
	for _, li := range lanIfaces {
		if li.iface.Index > 0 {
			if seenIfIdx[li.iface.Index] {
				continue
			}
			seenIfIdx[li.iface.Index] = true
			ifi := li.iface
			if err := p.JoinGroup(&ifi, group); err == nil {
				joinedAny = true
			}
			continue
		}
		// Platform-injected IPv4 without OS interface index (Android 11+): join by IPv4 address
		if li.ip4 != nil {
			if rawConn, err := conn.SyscallConn(); err == nil {
				var sockErr error
				if ctlErr := rawConn.Control(func(fd uintptr) {
					mreq := syscall.IPMreq{
						Multiaddr: [4]byte{ip4[0], ip4[1], ip4[2], ip4[3]},
						Interface: [4]byte{li.ip4[0], li.ip4[1], li.ip4[2], li.ip4[3]},
					}
					sockErr = syscall.SetsockoptIPMreq(int(fd), syscall.IPPROTO_IP, syscall.IP_ADD_MEMBERSHIP, &mreq)
				}); ctlErr == nil && sockErr == nil {
					joinedAny = true
				}
			}
		}
	}

	// Fallback to INADDR_ANY / system default interface if no LAN interface matched
	if !joinedAny {
		if rawConn, err := conn.SyscallConn(); err == nil {
			_ = rawConn.Control(func(fd uintptr) {
				mreq := syscall.IPMreq{
					Multiaddr: [4]byte{ip4[0], ip4[1], ip4[2], ip4[3]},
					Interface: [4]byte{0, 0, 0, 0},
				}
				_ = syscall.SetsockoptIPMreq(int(fd), syscall.IPPROTO_IP, syscall.IP_ADD_MEMBERSHIP, &mreq)
			})
		}
	}
}

func setMulticastInterfaceByIP(conn *net.UDPConn, ip4 net.IP) error {
	if conn == nil || len(ip4) < 4 {
		return fmt.Errorf("invalid multicast interface IP")
	}
	rawConn, err := conn.SyscallConn()
	if err != nil {
		return err
	}
	var sockErr error
	if ctlErr := rawConn.Control(func(fd uintptr) {
		sockErr = unix.SetsockoptInet4Addr(int(fd), unix.IPPROTO_IP, unix.IP_MULTICAST_IF,
			[4]byte{ip4[0], ip4[1], ip4[2], ip4[3]})
	}); ctlErr != nil {
		return ctlErr
	}
	return sockErr
}

// sendMulticastOnAllLAN sends a multicast UDP packet out through each active LAN interface
// explicitly using IP_MULTICAST_IF so Android does not route multicast over cellular data.
func sendMulticastOnAllLAN(conn *net.UDPConn, sendMu *sync.Mutex, dst *net.UDPAddr, buildPayload func(ifaceIP net.IP) []byte) {
	if conn == nil || dst == nil || buildPayload == nil {
		return
	}
	if sendMu != nil {
		sendMu.Lock()
		defer sendMu.Unlock()
	}

	p := ipv4.NewPacketConn(conn)
	lanIfaces := getLANInterfaces()
	if len(lanIfaces) == 0 {
		// Fallback for isolated test environments with only loopback
		payload := buildPayload(net.IPv4(127, 0, 0, 1))
		if len(payload) > 0 {
			_, _ = conn.WriteToUDP(payload, dst)
		}
		return
	}

	for _, li := range lanIfaces {
		var err error
		if li.iface.Index > 0 {
			ifi := li.iface
			err = p.SetMulticastInterface(&ifi)
		} else {
			err = setMulticastInterfaceByIP(conn, li.ip4)
		}
		if err != nil {
			continue
		}
		payload := buildPayload(li.ip4)
		if len(payload) > 0 {
			_, _ = conn.WriteToUDP(payload, dst)
		}
	}
}

// getAllLocalIPv4s returns all active LAN/Wi-Fi/Hotspot IPv4 addresses (excluding cellular/VPN/loopback).
func getAllLocalIPv4s() []net.IP {
	lanIfaces := getLANInterfaces()
	ips := make([]net.IP, 0, len(lanIfaces))
	seen := make(map[string]bool)
	for _, li := range lanIfaces {
		s := li.ip4.String()
		if !seen[s] {
			seen[s] = true
			ips = append(ips, li.ip4)
		}
	}
	return ips
}

// getBroadcastAddrs returns all LAN subnet broadcast IPv4 addresses (e.g. 192.168.1.255).
func getBroadcastAddrs() []net.IP {
	var bcasts []net.IP
	seen := make(map[string]bool)
	for _, li := range getLANInterfaces() {
		if li.ipNet == nil || len(li.ipNet.Mask) != 4 {
			continue
		}
		bcast := net.IP(make([]byte, 4))
		for i := 0; i < 4; i++ {
			bcast[i] = li.ip4[i] | ^li.ipNet.Mask[i]
		}
		s := bcast.String()
		if !seen[s] {
			seen[s] = true
			bcasts = append(bcasts, bcast)
		}
	}
	return bcasts
}

// getOutboundIPFor determines the local LAN IPv4 address matching target's subnet.
func getOutboundIPFor(target net.IP) net.IP {
	lanIfaces := getLANInterfaces()
	target4 := target.To4()

	// 1. Prefer direct subnet match on an active LAN/Wi-Fi/Hotspot interface (immune to VPN routing)
	if target4 != nil {
		for _, li := range lanIfaces {
			if li.ipNet != nil && li.ipNet.Contains(target4) {
				return li.ip4
			}
		}
	}

	// 2. If target is loopback (e.g., local test or same-device client), return primary LAN IP or 127.0.0.1
	if target != nil && target.IsLoopback() {
		if len(lanIfaces) > 0 {
			return lanIfaces[0].ip4
		}
		return net.IPv4(127, 0, 0, 1)
	}

	// 3. Probe kernel route only if it resolves to one of our allowed LAN IPs
	if target4 != nil {
		if conn, err := net.Dial("udp4", target4.String()+":80"); err == nil {
			localAddr, ok := conn.LocalAddr().(*net.UDPAddr)
			_ = conn.Close()
			if ok && localAddr != nil && localAddr.IP != nil {
				if local4 := localAddr.IP.To4(); local4 != nil {
					for _, li := range lanIfaces {
						if li.ip4.Equal(local4) {
							return local4
						}
					}
				}
			}
		}
	}

	// 4. Fallback to highest-priority LAN IP
	if len(lanIfaces) > 0 {
		return lanIfaces[0].ip4
	}
	return nil
}

// dnsQuestion represents a decoded DNS / mDNS / LLMNR question record.
type dnsQuestion struct {
	rawName   []byte
	nameLower string
	qtype     uint16
	qclass    uint16
}

// parseDNSQuestions decodes DNS header flags and Question records safely with bounds/pointer checks.
func parseDNSQuestions(pkt []byte) (flags uint16, opcode uint16, questions []dnsQuestion, ok bool) {
	if len(pkt) < 12 {
		return 0, 0, nil, false
	}
	flags = binary.BigEndian.Uint16(pkt[2:4])
	opcode = (flags >> 11) & 0x0F
	qdCount := int(binary.BigEndian.Uint16(pkt[4:6]))
	if qdCount == 0 {
		return flags, opcode, nil, true
	}
	if qdCount > 64 {
		qdCount = 64
	}

	offset := 12
	for i := 0; i < qdCount && offset < len(pkt); i++ {
		name, nextOff, valid := decodeDNSName(pkt, offset)
		if !valid || nextOff+4 > len(pkt) {
			break
		}
		qtype := binary.BigEndian.Uint16(pkt[nextOff : nextOff+2])
		qclass := binary.BigEndian.Uint16(pkt[nextOff+2 : nextOff+4])
		questions = append(questions, dnsQuestion{
			rawName:   encodeDNSName(name),
			nameLower: strings.ToLower(name),
			qtype:     qtype,
			qclass:    qclass,
		})
		offset = nextOff + 4
	}
	return flags, opcode, questions, true
}

func decodeDNSName(pkt []byte, start int) (string, int, bool) {
	var labels []string
	offset := start
	nextOff := -1
	jumped := false
	visited := make(map[int]bool)

	for {
		if offset >= len(pkt) {
			return "", 0, false
		}
		if visited[offset] {
			return "", 0, false
		}
		visited[offset] = true

		length := int(pkt[offset])
		if length == 0 {
			if !jumped {
				nextOff = offset + 1
			}
			break
		}
		// DNS name compression pointer (top two bits 11)
		if (length & 0xC0) == 0xC0 {
			if offset+1 >= len(pkt) {
				return "", 0, false
			}
			ptr := ((length & 0x3F) << 8) | int(pkt[offset+1])
			if ptr >= len(pkt) {
				return "", 0, false
			}
			if !jumped {
				nextOff = offset + 2
			}
			jumped = true
			offset = ptr
			continue
		}
		if (length & 0xC0) != 0 {
			return "", 0, false
		}
		offset++
		if offset+length > len(pkt) {
			return "", 0, false
		}
		labels = append(labels, string(pkt[offset:offset+length]))
		offset += length
	}
	if nextOff < 0 {
		nextOff = offset + 1
	}
	return strings.Join(labels, "."), nextOff, true
}

// extractXMLTag finds the content between <tag> and </...tag> or <:tag> and </...
func extractXMLTag(xml, tag string) string {
	openTag := "<" + tag + ">"
	start := strings.Index(xml, openTag)
	if start == -1 {
		start = strings.Index(xml, ":"+tag+">")
		if start == -1 {
			return ""
		}
		start = strings.Index(xml[start:], ">") + start + 1
	} else {
		start += len(openTag)
	}

	end := strings.Index(xml[start:], "</")
	if end == -1 {
		return ""
	}
	return strings.TrimSpace(xml[start : start+end])
}

// containsXMLOpenTag matches an XML opening tag like "<Tag>", "<Tag ", "<ns:Tag>", or "<ns:Tag "
// without accidentally matching "<ns:TagMatches>".
func containsXMLOpenTag(xmlStr, tag string) bool {
	return strings.Contains(xmlStr, "<"+tag+">") ||
		strings.Contains(xmlStr, "<"+tag+" ") ||
		strings.Contains(xmlStr, ":"+tag+">") ||
		strings.Contains(xmlStr, ":"+tag+" ")
}

// generateUUID returns a standard RFC 4122 v4 UUID string.
func generateUUID() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = (b[6] & 0x0f) | 0x40 // Version 4
	b[8] = (b[8] & 0x3f) | 0x80 // Variant 1
	return fmt.Sprintf("urn:uuid:%08x-%04x-%04x-%04x-%012x",
		b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}
