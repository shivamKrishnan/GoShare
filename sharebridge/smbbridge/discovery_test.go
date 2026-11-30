package smbbridge

import (
	"bytes"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"
)

func TestMDNSPacketGeneration(t *testing.T) {
	packet := buildMDNSResponse("TestServer", net.IPv4(192, 168, 1, 50), 4450, false)
	if len(packet) == 0 {
		t.Fatal("expected non-empty MDNS packet")
	}

	packetStr := string(packet)
	if !strings.Contains(packetStr, "TestServer") {
		t.Errorf("expected packet to contain TestServer, got %q", packetStr)
	}
	if !strings.Contains(packetStr, "_smb") {
		t.Errorf("expected packet to contain _smb, got %q", packetStr)
	}
	if !strings.Contains(packetStr, "_services") || !strings.Contains(packetStr, "_dns-sd") {
		t.Errorf("expected packet to contain DNS-SD service enumeration, got %q", packetStr)
	}

	// Verify RFC 6762 Section 10 TTLs:
	// 4500 seconds (0x00, 0x00, 0x11, 0x94) for service PTR/TXT
	ttl4500 := []byte{0x00, 0x00, 0x11, 0x94}
	if !bytes.Contains(packet, ttl4500) {
		t.Errorf("expected packet to contain 4500s TTL (0x00001194)")
	}
	// 120 seconds (0x00, 0x00, 0x00, 0x78) for host A/SRV
	ttl120 := []byte{0x00, 0x00, 0x00, 0x78}
	if !bytes.Contains(packet, ttl120) {
		t.Errorf("expected packet to contain 120s TTL (0x00000078)")
	}

	// Verify Goodbye packet has 0 TTL (RFC 6762 Section 10.1)
	goodbye := buildMDNSResponse("TestServer", net.IPv4(192, 168, 1, 50), 4450, true)
	if bytes.Contains(goodbye, ttl4500) || bytes.Contains(goodbye, ttl120) {
		t.Errorf("goodbye packet should not contain non-zero TTLs")
	}

	// Verify nil/IPv6 IP does not panic and returns nil
	if pkt := buildMDNSResponse("TestServer", nil, 4450, false); pkt != nil {
		t.Errorf("expected nil packet for nil IP")
	}
	if pkt := buildMDNSResponse("TestServer", net.ParseIP("fe80::1"), 4450, false); pkt != nil {
		t.Errorf("expected nil packet for IPv6 IP")
	}

	// Verify spaces in serverName produce valid .local hostname without spaces
	sanitized := buildMDNSResponse("My Android Phone", net.IPv4(192, 168, 1, 50), 4450, false)
	if !strings.Contains(string(sanitized), "My-Android-Phone") {
		t.Errorf("expected sanitized hostname My-Android-Phone in mDNS response")
	}
}

func buildDNSQueryPacket(name string, qtype uint16, qclass uint16, isResponse bool) []byte {
	var pkt []byte
	pkt = append(pkt, 0x12, 0x34) // TxID
	if isResponse {
		pkt = append(pkt, 0x84, 0x00) // QR=1
	} else {
		pkt = append(pkt, 0x00, 0x00) // QR=0
	}
	pkt = append(pkt, 0x00, 0x01) // QDCOUNT=1
	pkt = append(pkt, 0x00, 0x00) // ANCOUNT=0
	pkt = append(pkt, 0x00, 0x00) // NSCOUNT=0
	pkt = append(pkt, 0x00, 0x00) // ARCOUNT=0
	pkt = append(pkt, encodeDNSName(name)...)
	pkt = append(pkt, byte(qtype>>8), byte(qtype))
	pkt = append(pkt, byte(qclass>>8), byte(qclass))
	return pkt
}

func TestMDNSIgnoresResponsesNoStorm(t *testing.T) {
	// Our own mDNS response MUST NOT trigger a response (prevents infinite multicast storm)
	ownResp := buildMDNSResponse("GOSHARE-SMB", net.IPv4(192, 168, 1, 50), 4450, false)
	if respond, _ := shouldRespondMDNS(ownResp, "GOSHARE-SMB"); respond {
		t.Fatalf("shouldRespondMDNS must reject QR=1 response packets")
	}

	// Valid PTR query for _smb._tcp.local (QR=0) MUST trigger response
	ptrQuery := buildDNSQueryPacket("_smb._tcp.local", 12, 0x0001, false)
	if respond, unicast := shouldRespondMDNS(ptrQuery, "GOSHARE-SMB"); !respond || unicast {
		t.Fatalf("expected respond=true unicast=false for standard PTR query, got respond=%v unicast=%v", respond, unicast)
	}

	// Valid PTR query with QU bit (0x8001) MUST trigger unicast response
	quQuery := buildDNSQueryPacket("_smb._tcp.local", 12, 0x8001, false)
	if respond, unicast := shouldRespondMDNS(quQuery, "GOSHARE-SMB"); !respond || !unicast {
		t.Fatalf("expected respond=true unicast=true for QU query, got respond=%v unicast=%v", respond, unicast)
	}

	// AAAA query for <host>.local must be ignored
	aaaaQuery := buildDNSQueryPacket("goshare-smb.local", 28, 0x0001, false)
	if respond, _ := shouldRespondMDNS(aaaaQuery, "GOSHARE-SMB"); respond {
		t.Fatalf("should not respond to AAAA query for mDNS IPv4 host")
	}
}

func TestLLMNRQueryFiltering(t *testing.T) {
	ip := net.IPv4(192, 168, 1, 50)

	// Type A matching hostname -> valid response
	aQuery := buildDNSQueryPacket("GOSHARE-SMB", 1, 1, false)
	resp := buildLLMNRResponseForQuery(aQuery, "GOSHARE-SMB", ip)
	if len(resp) == 0 {
		t.Fatalf("expected LLMNR response for matching Type A query")
	}

	// Type AAAA matching hostname -> MUST be ignored (RFC 4795)
	aaaaQuery := buildDNSQueryPacket("GOSHARE-SMB", 28, 1, false)
	if r := buildLLMNRResponseForQuery(aaaaQuery, "GOSHARE-SMB", ip); len(r) != 0 {
		t.Fatalf("expected no LLMNR response for Type AAAA query, got %d bytes", len(r))
	}

	// Substring trap ("OTHER-GOSHARE-SMB") -> MUST be ignored
	otherQuery := buildDNSQueryPacket("OTHER-GOSHARE-SMB", 1, 1, false)
	if r := buildLLMNRResponseForQuery(otherQuery, "GOSHARE-SMB", ip); len(r) != 0 {
		t.Fatalf("expected no LLMNR response for non-exact hostname match")
	}

	// Response packet (QR=1) -> MUST be ignored
	qr1 := buildDNSQueryPacket("GOSHARE-SMB", 1, 1, true)
	if r := buildLLMNRResponseForQuery(qr1, "GOSHARE-SMB", ip); len(r) != 0 {
		t.Fatalf("expected no LLMNR response when QR=1")
	}
}

func TestWSDClassificationAndWorkgroup(t *testing.T) {
	if got := classifyWSDRequest(`<soap:Body><wsd:Probe><wsd:Types>pub:Computer</wsd:Types></wsd:Probe></soap:Body>`); got != "Probe" {
		t.Fatalf("expected Probe, got %q", got)
	}
	if got := classifyWSDRequest(`<soap:Body><wsd:ProbeMatches><wsd:ProbeMatch/></wsd:ProbeMatches></soap:Body>`); got != "" {
		t.Fatalf("expected ProbeMatches to be ignored, got %q", got)
	}
	if got := classifyWSDRequest(`<soap:Body><wsd:ResolveMatches><wsd:ResolveMatch/></wsd:ResolveMatches></soap:Body>`); got != "" {
		t.Fatalf("expected ResolveMatches to be ignored, got %q", got)
	}
	if got := classifyWSDRequest(`<soap:Body><wsd:Hello/></soap:Body>`); got != "" {
		t.Fatalf("expected Hello to be ignored, got %q", got)
	}

	hello := buildHelloMessageWithWorkgroup("urn:uuid:1", "Phone<1>", "HOMEGROUP", "192.168.1.5", 5357)
	for _, want := range []string{
		"ldap:///ou=HOMEGROUP",
		"<wsd:AppSequence InstanceId=",
		"<wsd:Types>wsdp:Device pub:Computer</wsd:Types>",
	} {
		if !strings.Contains(hello, want) {
			t.Fatalf("expected %q in Hello XML, got %s", want, hello)
		}
	}

	bye := buildByeMessage("urn:uuid:1")
	if !strings.Contains(bye, "<wsd:AppSequence InstanceId=") {
		t.Fatalf("expected <wsd:AppSequence in Bye XML, got %s", bye)
	}
}

func TestInterfaceExclusionFilter(t *testing.T) {
	excluded := []string{"lo", "rmnet_data0", "rmnet0", "ccmni0", "tun0", "ppp0", "wg0", "tailscale0", "v4-rmnet_data1", "dummy0"}
	for _, name := range excluded {
		if !isExcludedInterfaceName(name) {
			t.Errorf("expected interface %q to be excluded", name)
		}
	}
	allowed := []string{"wlan0", "ap0", "swlan0", "eth0", "enp3s0", "rndis0"}
	for _, name := range allowed {
		if isExcludedInterfaceName(name) {
			t.Errorf("expected interface %q to be allowed", name)
		}
	}
}

func TestSetLocalAddressesAndFiltering(t *testing.T) {
	defer SetLocalAddresses("")

	SetLocalAddresses("wlan0=192.168.55.20/24,rmnet_data0=10.0.0.5/24,tun0=10.8.0.1/24,wg0=100.64.0.2/24,192.168.55.20")

	ips := getAllLocalIPv4s()
	containsIP := func(list []net.IP, target string) bool {
		for _, ip := range list {
			if ip != nil && ip.String() == target {
				return true
			}
		}
		return false
	}

	if !containsIP(ips, "192.168.55.20") {
		t.Fatalf("expected injected LAN IP 192.168.55.20 in %v", ips)
	}
	for _, rejected := range []string{"10.0.0.5", "10.8.0.1", "100.64.0.2"} {
		if containsIP(ips, rejected) {
			t.Fatalf("expected excluded/CGNAT IP %s to be filtered out from %v", rejected, ips)
		}
	}

	if !isLocalIP(net.IPv4(192, 168, 55, 20)) {
		t.Fatalf("expected isLocalIP to recognize injected IP 192.168.55.20")
	}
	if isLocalIP(net.IPv4(192, 0, 2, 123)) {
		t.Fatalf("expected isLocalIP to return false for unrelated TEST-NET IP")
	}

	bcasts := getBroadcastAddrs()
	if !containsIP(bcasts, "192.168.55.255") {
		t.Fatalf("expected subnet broadcast 192.168.55.255 in %v", bcasts)
	}

	out := getOutboundIPFor(net.IPv4(192, 168, 55, 99))
	if out == nil || out.String() != "192.168.55.20" {
		t.Fatalf("expected getOutboundIPFor(192.168.55.99) == 192.168.55.20, got %v", out)
	}

	// Verify formats without interface name or without CIDR mask
	parsed := parseLocalAddressList("192.168.77.10/24; 192.168.88.10; ap0=192.168.43.1/24")
	if len(parsed) != 3 {
		t.Fatalf("expected 3 parsed LAN interfaces, got %d", len(parsed))
	}
	if parsed[0].ip4.String() != "192.168.77.10" || parsed[0].ipNet == nil {
		t.Fatalf("unexpected parsed[0]: %+v", parsed[0])
	}
	if parsed[1].ip4.String() != "192.168.88.10" || parsed[1].ipNet == nil {
		t.Fatalf("expected default /24 ipNet for bare IP parsed[1]: %+v", parsed[1])
	}
	ones, bits := parsed[1].ipNet.Mask.Size()
	if ones != 24 || bits != 32 {
		t.Fatalf("expected default /24 mask for bare IP, got /%d (bits=%d)", ones, bits)
	}
	if parsed[2].iface.Name != "ap0" || parsed[2].score != 100 {
		t.Fatalf("expected ap0 score 100, got name=%q score=%d", parsed[2].iface.Name, parsed[2].score)
	}
}

func TestDebounceDiscoveryLogging(t *testing.T) {
	key := "test-peer:192.168.1.99"
	cooldown := 50 * time.Millisecond

	if !shouldLogDiscovery(key, cooldown) {
		t.Errorf("first call should return true")
	}
	if shouldLogDiscovery(key, cooldown) {
		t.Errorf("immediate repeat call should return false (debounced)")
	}
	time.Sleep(60 * time.Millisecond)
	if !shouldLogDiscovery(key, cooldown) {
		t.Errorf("call after cooldown should return true")
	}
}

func TestWSDiscoveryMetadataAndProbe(t *testing.T) {
	wsd := newWSDServer()
	err := wsd.start("TestPC", "WORKGROUP", 4450)
	if err != nil {
		t.Fatalf("failed to start WS-Discovery responder: %v", err)
	}
	defer wsd.stop()

	if wsd.httpPort == 0 {
		t.Fatal("expected non-zero HTTP metadata port")
	}

	// Test HTTP SOAP WS-Transfer Get Request (Windows Explorer format)
	httpURL := fmt.Sprintf("http://127.0.0.1:%d/wsd", wsd.httpPort)
	soapReq := `<?xml version="1.0" encoding="utf-8"?>
<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing">
  <soap:Header>
    <wsa:Action>http://schemas.xmlsoap.org/ws/2004/09/transfer/Get</wsa:Action>
    <wsa:MessageID>urn:uuid:test-message-id-1234</wsa:MessageID>
  </soap:Header>
  <soap:Body/>
</soap:Envelope>`

	hResp, err := http.Post(httpURL, "application/soap+xml; charset=utf-8", bytes.NewBufferString(soapReq))
	if err != nil {
		t.Fatalf("failed to query WS-Discovery HTTP endpoint: %v", err)
	}
	defer hResp.Body.Close()

	if hResp.StatusCode != http.StatusOK {
		t.Fatalf("expected HTTP 200, got %d", hResp.StatusCode)
	}

	body, err := io.ReadAll(hResp.Body)
	if err != nil {
		t.Fatalf("failed to read response body: %v", err)
	}

	bodyStr := string(body)
	for _, want := range []string{
		"http://schemas.xmlsoap.org/ws/2004/09/transfer/GetResponse",
		"test-message-id-1234",
		"wsdp:ThisModel",
		"wsdp:ThisDevice",
		"wsdp:Relationship",
		"http://schemas.xmlsoap.org/ws/2006/02/devprof/host",
		"<pub:Computer>TestPC/Workgroup:WORKGROUP</pub:Computer>",
	} {
		if !strings.Contains(bodyStr, want) {
			t.Errorf("expected %q in SOAP response, got %s", want, bodyStr)
		}
	}

	// Also verify MEX GetMetadata returns GetMetadataResponse
	mexReq := strings.ReplaceAll(soapReq, "http://schemas.xmlsoap.org/ws/2004/09/transfer/Get", "http://schemas.xmlsoap.org/ws/2004/09/mex/GetMetadata/Request")
	mexResp, err := http.Post(httpURL, "application/soap+xml; charset=utf-8", bytes.NewBufferString(mexReq))
	if err != nil {
		t.Fatalf("failed MEX HTTP POST: %v", err)
	}
	mexBody, _ := io.ReadAll(mexResp.Body)
	_ = mexResp.Body.Close()
	if !strings.Contains(string(mexBody), "GetMetadataResponse") {
		t.Errorf("expected GetMetadataResponse in MEX reply, got %s", string(mexBody))
	}

	// Test ProbeMatches and ResolveMatches XML structure
	probeResp := buildProbeMatchesResponseWithWorkgroup("urn:uuid:test-probe-1", wsd.endpointUUID, "TestPC", "MYWORKGROUP", "127.0.0.1", wsd.httpPort)
	for _, want := range []string{
		"ProbeMatches",
		"<wsd:AppSequence InstanceId=",
		"<wsd:Types>wsdp:Device pub:Computer</wsd:Types>",
		"ldap:///ou=MYWORKGROUP",
	} {
		if !strings.Contains(probeResp, want) {
			t.Errorf("expected %q in probe response, got %s", want, probeResp)
		}
	}

	resolveResp := buildResolveMatchesResponse("urn:uuid:test-resolve-1", wsd.endpointUUID, "TestPC", "127.0.0.1", wsd.httpPort)
	for _, want := range []string{
		"ResolveMatches",
		"<wsd:AppSequence InstanceId=",
		"<wsd:Types>wsdp:Device pub:Computer</wsd:Types>",
	} {
		if !strings.Contains(resolveResp, want) {
			t.Errorf("expected %q in resolve response, got %s", want, resolveResp)
		}
	}
}

func TestDiscoveryManagerLifecycle(t *testing.T) {
	mgr := NewDiscoveryManager()
	if mgr.IsRunning() {
		t.Fatal("expected manager not running initially")
	}

	err := mgr.Start("MyServer", "WORKGROUP", 4450)
	if err != nil {
		t.Fatalf("failed to start DiscoveryManager: %v", err)
	}

	if !mgr.IsRunning() {
		t.Fatal("expected manager to be running")
	}

	time.Sleep(100 * time.Millisecond)

	err = mgr.Stop()
	if err != nil {
		t.Fatalf("failed to stop DiscoveryManager: %v", err)
	}

	if mgr.IsRunning() {
		t.Fatal("expected manager to be stopped")
	}
}
