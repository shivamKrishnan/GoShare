package smbbridge

import (
	"context"
	"fmt"
	"net"
	"strings"
	"sync"

	log "github.com/sirupsen/logrus"
)

// llmnrServer responds to Link-Local Multicast Name Resolution (LLMNR) queries
// on UDP 224.0.0.252:5355 for Windows and Linux hostname resolution.
type llmnrServer struct {
	mu         sync.Mutex
	conn       *net.UDPConn
	cancel     context.CancelFunc
	serverName string
	running    bool
}

func newLLMNRServer() *llmnrServer {
	return &llmnrServer{}
}

func (l *llmnrServer) start(serverName string) error {
	l.mu.Lock()
	defer l.mu.Unlock()

	if l.running {
		return nil
	}

	conn, err := listenMulticastWithReuse(5355)
	if err != nil {
		return fmt.Errorf("llmnr listen failed on 5355: %w", err)
	}

	joinMulticastGroup(conn, net.IPv4(224, 0, 0, 252))

	ctx, cancel := context.WithCancel(context.Background())
	l.conn = conn
	l.cancel = cancel
	cleanName := strings.TrimSpace(serverName)
	if cleanName == "" {
		cleanName = "Android-SMB"
	}
	l.serverName = cleanName
	l.running = true

	log.Infof("[LLMNR] Service started on port 5355 for %q", l.serverName)
	go l.serve(ctx, conn, l.serverName)
	return nil
}

func (l *llmnrServer) stop() {
	l.mu.Lock()
	defer l.mu.Unlock()

	if !l.running {
		return
	}
	if l.cancel != nil {
		l.cancel()
		l.cancel = nil
	}
	if l.conn != nil {
		_ = l.conn.Close()
		l.conn = nil
	}
	l.running = false
	log.Infof("[LLMNR] Service stopped")
}

func (l *llmnrServer) refreshNetwork() {
	l.mu.Lock()
	conn := l.conn
	running := l.running
	l.mu.Unlock()

	if !running || conn == nil {
		return
	}
	joinMulticastGroup(conn, net.IPv4(224, 0, 0, 252))
}

// buildLLMNRResponseForQuery validates an incoming LLMNR query packet (RFC 4795) and returns
// a Type A (IPv4) response ONLY when it is a standard query (QR=0, Opcode=0) matching
// our hostname for Type A (1) or ANY (255). AAAA queries are ignored.
func buildLLMNRResponseForQuery(pkt []byte, serverName string, localIP net.IP) []byte {
	ip4 := localIP.To4()
	if ip4 == nil {
		return nil
	}
	flags, opcode, questions, ok := parseDNSQuestions(pkt)
	if !ok {
		return nil
	}
	// RFC 4795 Section 2.1: Must be a standard query (QR=0, Opcode=0) with 1 question
	if (flags&0x8000) != 0 || opcode != 0 || len(questions) != 1 {
		return nil
	}

	q := questions[0]
	qclass := q.qclass & 0x7FFF
	if qclass != 1 && qclass != 255 {
		return nil
	}
	// Respond ONLY to A (1) or ANY (255); ignore AAAA (28) etc.
	if q.qtype != 1 && q.qtype != 255 {
		return nil
	}

	rawTarget := strings.ToLower(strings.TrimSpace(serverName))
	sanitizedHost := strings.ToLower(sanitizeMDNSHostname(serverName))
	if q.nameLower != rawTarget &&
		q.nameLower != sanitizedHost &&
		q.nameLower != sanitizedHost+".local" {
		return nil
	}

	// Build LLMNR Response preserving Transaction ID and queried QNAME
	var resp []byte
	resp = append(resp, pkt[0], pkt[1]) // Transaction ID
	resp = append(resp, 0x80, 0x00)     // Flags: QR=1 Response
	resp = append(resp, 0x00, 0x01)     // Questions: 1
	resp = append(resp, 0x00, 0x01)     // Answers: 1
	resp = append(resp, 0x00, 0x00)     // Nameservers: 0
	resp = append(resp, 0x00, 0x00)     // Additional: 0

	// Question section:
	resp = append(resp, q.rawName...)
	resp = append(resp, byte(q.qtype>>8), byte(q.qtype))
	resp = append(resp, 0x00, 0x01) // Class: IN

	// Answer section (Type A):
	resp = append(resp, q.rawName...)
	resp = append(resp, 0x00, 0x01)             // Type: A
	resp = append(resp, 0x00, 0x01)             // Class: IN
	resp = append(resp, 0x00, 0x00, 0x00, 0x1E) // TTL: 30s
	resp = append(resp, 0x00, 0x04)             // Length: 4
	resp = append(resp, ip4[:4]...)

	return resp
}

func (l *llmnrServer) serve(ctx context.Context, conn *net.UDPConn, serverName string) {
	buf := make([]byte, 2048)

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

		localIP := getOutboundIPFor(remoteAddr.IP)
		if localIP == nil || localIP.To4() == nil {
			continue
		}

		resp := buildLLMNRResponseForQuery(buf[:nRead], serverName, localIP)
		if len(resp) > 0 {
			_, _ = conn.WriteToUDP(resp, remoteAddr)
		}
	}
}
