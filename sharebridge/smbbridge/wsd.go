package smbbridge

import (
	"bytes"
	"context"
	"crypto/sha256"
	"fmt"
	"html"
	"io"
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	log "github.com/sirupsen/logrus"
)

var (
	wsdDefaultInstanceID = uint64(time.Now().Unix())
	wsdDefaultMsgSeq     atomic.Uint64
)

// deterministicEndpointUUID derives a stable RFC 4122 UUID from serverName so
// Windows WS-Discovery caches retain the same device identity across network/repeater changes.
func deterministicEndpointUUID(serverName string) string {
	clean := strings.ToLower(strings.TrimSpace(serverName))
	if clean == "" {
		clean = "android-smb"
	}
	sum := sha256.Sum256([]byte("goshare-smb-wsd:" + clean))
	b := sum[:16]
	b[6] = (b[6] & 0x0f) | 0x40 // Version 4
	b[8] = (b[8] & 0x3f) | 0x80 // Variant 1
	return fmt.Sprintf("urn:uuid:%08x-%04x-%04x-%04x-%012x",
		b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}

// wsdServer responds to WS-Discovery (WSD) UDP multicast queries on 239.255.255.250:3702
// and hosts the DPWS HTTP metadata endpoint for Windows 10 & 11 Explorer.
type wsdServer struct {
	mu           sync.Mutex
	sendMu       sync.Mutex
	conn         *net.UDPConn
	httpServer   *http.Server
	httpListener net.Listener
	httpPort     int
	serverName   string
	workgroup    string
	smbPort      int
	endpointUUID string
	instanceID   uint64
	msgSeq       atomic.Uint64
	cancel       context.CancelFunc
	running      bool
}

func newWSDServer() *wsdServer {
	return &wsdServer{}
}

func (w *wsdServer) nextAppSequence() (uint64, uint64) {
	inst := w.instanceID
	if inst == 0 {
		inst = wsdDefaultInstanceID
	}
	return inst, w.msgSeq.Add(1)
}

func formatAppSequence(instanceID, msgNum uint64) string {
	if instanceID == 0 {
		instanceID = wsdDefaultInstanceID
	}
	if msgNum == 0 {
		msgNum = wsdDefaultMsgSeq.Add(1)
	}
	return fmt.Sprintf(`<wsd:AppSequence InstanceId="%d" MessageNumber="%d"/>`, instanceID, msgNum)
}

func (w *wsdServer) start(serverName, workgroup string, smbPort int) error {
	w.mu.Lock()
	defer w.mu.Unlock()

	if w.running {
		return nil
	}

	cleanName := strings.TrimSpace(serverName)
	if cleanName == "" {
		cleanName = "Android-SMB"
	}
	cleanWorkgroup := strings.TrimSpace(workgroup)
	if cleanWorkgroup == "" {
		cleanWorkgroup = "WORKGROUP"
	}

	// 1. Launch HTTP SOAP Metadata Server for Windows transfer/Get & MEX
	httpLn, err := net.Listen("tcp4", ":5357")
	if err != nil {
		// Fallback to dynamic port if 5357 is occupied
		httpLn, err = net.Listen("tcp4", ":0")
	}
	if err != nil {
		return fmt.Errorf("WS-Discovery HTTP metadata listen failed: %w", err)
	}
	httpPort := httpLn.Addr().(*net.TCPAddr).Port

	// 2. Launch UDP Multicast listener on 3702
	conn, err := listenMulticastWithReuse(3702)
	if err != nil {
		_ = httpLn.Close()
		return fmt.Errorf("WS-Discovery listen failed on 3702: %w", err)
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/", w.handleHTTPMetadata)
	httpSrv := &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 5 * time.Second,
		IdleTimeout:       10 * time.Second,
	}

	joinMulticastGroup(conn, net.IPv4(239, 255, 255, 250))

	ctx, cancel := context.WithCancel(context.Background())
	w.serverName = cleanName
	w.workgroup = cleanWorkgroup
	w.smbPort = smbPort
	w.endpointUUID = deterministicEndpointUUID(cleanName)
	w.instanceID = uint64(time.Now().Unix())
	w.msgSeq.Store(0)
	w.httpListener = httpLn
	w.httpPort = httpPort
	w.httpServer = httpSrv
	w.conn = conn
	w.cancel = cancel
	w.running = true

	go func() {
		_ = httpSrv.Serve(httpLn)
	}()

	LogEvent(fmt.Sprintf("[VERBOSE] 📡 [WS-Discovery] Service started for %q (Workgroup: %q, HTTP Metadata Port: %d)",
		w.serverName, w.workgroup, w.httpPort))

	go w.serve(ctx, conn, cleanName, cleanWorkgroup)
	w.sendHello(conn, w.endpointUUID, cleanName, cleanWorkgroup, httpPort)

	return nil
}

func (w *wsdServer) refreshNetwork() {
	w.mu.Lock()
	conn := w.conn
	endpoint := w.endpointUUID
	serverName := w.serverName
	workgroup := w.workgroup
	httpPort := w.httpPort
	running := w.running
	w.mu.Unlock()

	if !running || conn == nil || httpPort <= 0 {
		return
	}
	joinMulticastGroup(conn, net.IPv4(239, 255, 255, 250))
	w.sendHello(conn, endpoint, serverName, workgroup, httpPort)
}

func (w *wsdServer) stop() {
	w.mu.Lock()
	if !w.running {
		w.mu.Unlock()
		return
	}
	conn := w.conn
	httpServer := w.httpServer
	httpListener := w.httpListener
	cancel := w.cancel
	endpoint := w.endpointUUID

	w.conn = nil
	w.httpServer = nil
	w.httpListener = nil
	w.httpPort = 0
	w.cancel = nil
	w.running = false
	w.mu.Unlock()

	if conn != nil && endpoint != "" {
		w.sendBye(conn, endpoint)
	}

	if cancel != nil {
		cancel()
	}
	if httpServer != nil {
		ctx, cancelTimeout := context.WithTimeout(context.Background(), 500*time.Millisecond)
		_ = httpServer.Shutdown(ctx)
		cancelTimeout()
	}
	if httpListener != nil {
		_ = httpListener.Close()
	}
	if conn != nil {
		_ = conn.Close()
	}
	log.Infof("[WS-Discovery] Service stopped cleanly")
}

func (w *wsdServer) handleHTTPMetadata(rw http.ResponseWriter, req *http.Request) {
	body, err := io.ReadAll(io.LimitReader(req.Body, 65536))
	if err != nil {
		http.Error(rw, "bad request", http.StatusBadRequest)
		return
	}

	reqStr := string(body)
	msgID := extractXMLTag(reqStr, "MessageID")
	reqAction := extractXMLTag(reqStr, "Action")

	w.mu.Lock()
	endpoint := w.endpointUUID
	name := w.serverName
	workgroup := w.workgroup
	w.mu.Unlock()

	remoteHost, _, err := net.SplitHostPort(req.RemoteAddr)
	if err != nil {
		remoteHost = req.RemoteAddr
	}
	if shouldLogDiscovery("wsd-http:"+remoteHost, 60*time.Second) {
		LogEvent(fmt.Sprintf("[VERBOSE] 📡 [WS-Discovery] HTTP Metadata queried from %s", req.RemoteAddr))
	}

	resp := buildMetadataResponseForAction(msgID, endpoint, name, workgroup, reqAction)
	rw.Header().Set("Content-Type", "application/soap+xml; charset=utf-8")
	rw.WriteHeader(http.StatusOK)
	_, _ = rw.Write([]byte(resp))
}

// classifyWSDRequest determines if an incoming WS-Discovery SOAP packet is a Probe or Resolve query,
// ignoring ProbeMatches, ResolveMatches, Hello, and Bye messages to avoid loops.
func classifyWSDRequest(payload string) string {
	if containsXMLOpenTag(payload, "ProbeMatches") ||
		containsXMLOpenTag(payload, "ResolveMatches") ||
		containsXMLOpenTag(payload, "Hello") ||
		containsXMLOpenTag(payload, "Bye") {
		return ""
	}
	if containsXMLOpenTag(payload, "Probe") || strings.Contains(payload, "/discovery/Probe<") {
		return "Probe"
	}
	if containsXMLOpenTag(payload, "Resolve") || strings.Contains(payload, "/discovery/Resolve<") {
		return "Resolve"
	}
	return ""
}

func (w *wsdServer) serve(ctx context.Context, conn *net.UDPConn, serverName, workgroup string) {
	buf := make([]byte, 4096)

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
		if remoteAddr == nil || nRead == 0 {
			continue
		}
		if !remoteAddr.IP.IsLoopback() && isLocalIP(remoteAddr.IP) {
			continue
		}

		payload := string(buf[:nRead])
		reqType := classifyWSDRequest(payload)
		if reqType == "" {
			continue
		}

		w.mu.Lock()
		endpoint := w.endpointUUID
		httpPort := w.httpPort
		w.mu.Unlock()
		if httpPort <= 0 {
			continue
		}

		localIP := getOutboundIPFor(remoteAddr.IP)
		if localIP == nil || localIP.To4() == nil {
			continue
		}

		msgID := extractXMLTag(payload, "MessageID")
		instID, msgNum := w.nextAppSequence()
		switch reqType {
		case "Probe":
			resp := buildProbeMatchesWithSeq(msgID, endpoint, serverName, workgroup, localIP.To4().String(), httpPort, instID, msgNum)
			_, _ = conn.WriteToUDP([]byte(resp), remoteAddr)
			if shouldLogDiscovery("wsd-probe:"+remoteAddr.IP.String(), 60*time.Second) {
				LogEvent(fmt.Sprintf("[VERBOSE] 📡 [WS-Discovery] Probe match sent to %s", remoteAddr.String()))
			}
		case "Resolve":
			resp := buildResolveMatchesWithSeq(msgID, endpoint, serverName, workgroup, localIP.To4().String(), httpPort, instID, msgNum)
			_, _ = conn.WriteToUDP([]byte(resp), remoteAddr)
			if shouldLogDiscovery("wsd-resolve:"+remoteAddr.IP.String(), 60*time.Second) {
				LogEvent(fmt.Sprintf("[VERBOSE] 📡 [WS-Discovery] Resolve match sent to %s", remoteAddr.String()))
			}
		}
	}
}

func (w *wsdServer) sendHello(conn *net.UDPConn, endpoint, serverName, workgroup string, httpPort int) {
	if conn == nil || httpPort <= 0 {
		return
	}
	mcastDst := &net.UDPAddr{
		IP:   net.IPv4(239, 255, 255, 250),
		Port: 3702,
	}
	instID, msgNum := w.nextAppSequence()
	sendMulticastOnAllLAN(conn, &w.sendMu, mcastDst, func(ifaceIP net.IP) []byte {
		return []byte(buildHelloWithSeq(endpoint, serverName, workgroup, ifaceIP.String(), httpPort, instID, msgNum))
	})
}

func (w *wsdServer) sendBye(conn *net.UDPConn, endpoint string) {
	if conn == nil {
		return
	}
	mcastDst := &net.UDPAddr{
		IP:   net.IPv4(239, 255, 255, 250),
		Port: 3702,
	}
	instID, msgNum := w.nextAppSequence()
	bye := []byte(buildByeWithSeq(endpoint, instID, msgNum))
	sendMulticastOnAllLAN(conn, &w.sendMu, mcastDst, func(_ net.IP) []byte {
		return bye
	})
}

func buildHelloMessage(endpoint, serverName, ip string, httpPort int) string {
	return buildHelloMessageWithWorkgroup(endpoint, serverName, "WORKGROUP", ip, httpPort)
}

func buildHelloMessageWithWorkgroup(endpoint, serverName, workgroup, ip string, httpPort int) string {
	return buildHelloWithSeq(endpoint, serverName, workgroup, ip, httpPort, wsdDefaultInstanceID, wsdDefaultMsgSeq.Add(1))
}

func buildHelloWithSeq(endpoint, serverName, workgroup, ip string, httpPort int, instanceID, msgNum uint64) string {
	msgUUID := generateUUID()
	wg := strings.TrimSpace(workgroup)
	if wg == "" {
		wg = "WORKGROUP"
	}
	var b bytes.Buffer
	b.WriteString(`<?xml version="1.0" encoding="utf-8"?>`)
	b.WriteString(`<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof" xmlns:pub="http://schemas.microsoft.com/windows/pub/2005/07">`)
	b.WriteString(`<soap:Header>`)
	b.WriteString(`<wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>`)
	b.WriteString(`<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Hello</wsa:Action>`)
	b.WriteString(fmt.Sprintf(`<wsa:MessageID>%s</wsa:MessageID>`, html.EscapeString(msgUUID)))
	b.WriteString(formatAppSequence(instanceID, msgNum))
	b.WriteString(`</soap:Header>`)
	b.WriteString(`<soap:Body>`)
	b.WriteString(`<wsd:Hello>`)
	b.WriteString(fmt.Sprintf(`<wsa:EndpointReference><wsa:Address>%s</wsa:Address></wsa:EndpointReference>`, html.EscapeString(endpoint)))
	b.WriteString(`<wsd:Types>wsdp:Device pub:Computer</wsd:Types>`)
	b.WriteString(fmt.Sprintf(`<wsd:Scopes>ldap:///ou=%s</wsd:Scopes>`, html.EscapeString(wg)))
	b.WriteString(fmt.Sprintf(`<wsd:XAddrs>http://%s:%d/wsd</wsd:XAddrs>`, html.EscapeString(ip), httpPort))
	b.WriteString(`<wsd:MetadataVersion>1</wsd:MetadataVersion>`)
	b.WriteString(`</wsd:Hello>`)
	b.WriteString(`</soap:Body>`)
	b.WriteString(`</soap:Envelope>`)
	return b.String()
}

func buildByeMessage(endpoint string) string {
	return buildByeWithSeq(endpoint, wsdDefaultInstanceID, wsdDefaultMsgSeq.Add(1))
}

func buildByeWithSeq(endpoint string, instanceID, msgNum uint64) string {
	msgUUID := generateUUID()
	var b bytes.Buffer
	b.WriteString(`<?xml version="1.0" encoding="utf-8"?>`)
	b.WriteString(`<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery">`)
	b.WriteString(`<soap:Header>`)
	b.WriteString(`<wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>`)
	b.WriteString(`<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Bye</wsa:Action>`)
	b.WriteString(fmt.Sprintf(`<wsa:MessageID>%s</wsa:MessageID>`, html.EscapeString(msgUUID)))
	b.WriteString(formatAppSequence(instanceID, msgNum))
	b.WriteString(`</soap:Header>`)
	b.WriteString(`<soap:Body>`)
	b.WriteString(`<wsd:Bye>`)
	b.WriteString(fmt.Sprintf(`<wsa:EndpointReference><wsa:Address>%s</wsa:Address></wsa:EndpointReference>`, html.EscapeString(endpoint)))
	b.WriteString(`</wsd:Bye>`)
	b.WriteString(`</soap:Body>`)
	b.WriteString(`</soap:Envelope>`)
	return b.String()
}

func buildProbeMatchesResponse(relatesTo, endpoint, serverName, ip string, httpPort int) string {
	return buildProbeMatchesResponseWithWorkgroup(relatesTo, endpoint, serverName, "WORKGROUP", ip, httpPort)
}

func buildProbeMatchesResponseWithWorkgroup(relatesTo, endpoint, serverName, workgroup, ip string, httpPort int) string {
	return buildProbeMatchesWithSeq(relatesTo, endpoint, serverName, workgroup, ip, httpPort, wsdDefaultInstanceID, wsdDefaultMsgSeq.Add(1))
}

func buildProbeMatchesWithSeq(relatesTo, endpoint, serverName, workgroup, ip string, httpPort int, instanceID, msgNum uint64) string {
	msgUUID := generateUUID()
	wg := strings.TrimSpace(workgroup)
	if wg == "" {
		wg = "WORKGROUP"
	}
	var b bytes.Buffer
	b.WriteString(`<?xml version="1.0" encoding="utf-8"?>`)
	b.WriteString(`<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof" xmlns:pub="http://schemas.microsoft.com/windows/pub/2005/07">`)
	b.WriteString(`<soap:Header>`)
	b.WriteString(`<wsa:To>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</wsa:To>`)
	b.WriteString(`<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/ProbeMatches</wsa:Action>`)
	b.WriteString(fmt.Sprintf(`<wsa:MessageID>%s</wsa:MessageID>`, html.EscapeString(msgUUID)))
	b.WriteString(fmt.Sprintf(`<wsa:RelatesTo>%s</wsa:RelatesTo>`, html.EscapeString(relatesTo)))
	b.WriteString(formatAppSequence(instanceID, msgNum))
	b.WriteString(`</soap:Header>`)
	b.WriteString(`<soap:Body>`)
	b.WriteString(`<wsd:ProbeMatches>`)
	b.WriteString(`<wsd:ProbeMatch>`)
	b.WriteString(fmt.Sprintf(`<wsa:EndpointReference><wsa:Address>%s</wsa:Address></wsa:EndpointReference>`, html.EscapeString(endpoint)))
	b.WriteString(`<wsd:Types>wsdp:Device pub:Computer</wsd:Types>`)
	b.WriteString(fmt.Sprintf(`<wsd:Scopes>ldap:///ou=%s</wsd:Scopes>`, html.EscapeString(wg)))
	b.WriteString(fmt.Sprintf(`<wsd:XAddrs>http://%s:%d/wsd</wsd:XAddrs>`, html.EscapeString(ip), httpPort))
	b.WriteString(`<wsd:MetadataVersion>1</wsd:MetadataVersion>`)
	b.WriteString(`</wsd:ProbeMatch>`)
	b.WriteString(`</wsd:ProbeMatches>`)
	b.WriteString(`</soap:Body>`)
	b.WriteString(`</soap:Envelope>`)
	return b.String()
}

func buildResolveMatchesResponse(relatesTo, endpoint, serverName, ip string, httpPort int) string {
	return buildResolveMatchesWithSeq(relatesTo, endpoint, serverName, "WORKGROUP", ip, httpPort, wsdDefaultInstanceID, wsdDefaultMsgSeq.Add(1))
}

func buildResolveMatchesWithSeq(relatesTo, endpoint, serverName, workgroup, ip string, httpPort int, instanceID, msgNum uint64) string {
	msgUUID := generateUUID()
	wg := strings.TrimSpace(workgroup)
	if wg == "" {
		wg = "WORKGROUP"
	}
	var b bytes.Buffer
	b.WriteString(`<?xml version="1.0" encoding="utf-8"?>`)
	b.WriteString(`<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof" xmlns:pub="http://schemas.microsoft.com/windows/pub/2005/07">`)
	b.WriteString(`<soap:Header>`)
	b.WriteString(`<wsa:To>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</wsa:To>`)
	b.WriteString(`<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/ResolveMatches</wsa:Action>`)
	b.WriteString(fmt.Sprintf(`<wsa:MessageID>%s</wsa:MessageID>`, html.EscapeString(msgUUID)))
	b.WriteString(fmt.Sprintf(`<wsa:RelatesTo>%s</wsa:RelatesTo>`, html.EscapeString(relatesTo)))
	b.WriteString(formatAppSequence(instanceID, msgNum))
	b.WriteString(`</soap:Header>`)
	b.WriteString(`<soap:Body>`)
	b.WriteString(`<wsd:ResolveMatches>`)
	b.WriteString(`<wsd:ResolveMatch>`)
	b.WriteString(fmt.Sprintf(`<wsa:EndpointReference><wsa:Address>%s</wsa:Address></wsa:EndpointReference>`, html.EscapeString(endpoint)))
	b.WriteString(`<wsd:Types>wsdp:Device pub:Computer</wsd:Types>`)
	b.WriteString(fmt.Sprintf(`<wsd:Scopes>ldap:///ou=%s</wsd:Scopes>`, html.EscapeString(wg)))
	b.WriteString(fmt.Sprintf(`<wsd:XAddrs>http://%s:%d/wsd</wsd:XAddrs>`, html.EscapeString(ip), httpPort))
	b.WriteString(`<wsd:MetadataVersion>1</wsd:MetadataVersion>`)
	b.WriteString(`</wsd:ResolveMatch>`)
	b.WriteString(`</wsd:ResolveMatches>`)
	b.WriteString(`</soap:Body>`)
	b.WriteString(`</soap:Envelope>`)
	return b.String()
}

func buildMetadataGetResponse(relatesTo, endpoint, serverName, workgroup string) string {
	return buildMetadataResponseForAction(relatesTo, endpoint, serverName, workgroup, "")
}

func buildMetadataResponseForAction(relatesTo, endpoint, serverName, workgroup, reqAction string) string {
	msgUUID := generateUUID()
	cleanName := strings.TrimSpace(serverName)
	if cleanName == "" {
		cleanName = "Android-SMB"
	}
	wg := strings.TrimSpace(workgroup)
	if wg == "" {
		wg = "WORKGROUP"
	}

	respAction := "http://schemas.xmlsoap.org/ws/2004/09/transfer/GetResponse"
	if strings.Contains(reqAction, "GetMetadata") {
		respAction = "http://schemas.xmlsoap.org/ws/2004/09/mex/GetMetadataResponse"
	}

	var b bytes.Buffer
	b.WriteString(`<?xml version="1.0" encoding="utf-8"?>`)
	b.WriteString(`<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsx="http://schemas.xmlsoap.org/ws/2004/09/mex" xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof" xmlns:pub="http://schemas.microsoft.com/windows/pub/2005/07">`)
	b.WriteString(`<soap:Header>`)
	b.WriteString(`<wsa:To>http://schemas.xmlsoap.org/ws/2004/08/addressing/role/anonymous</wsa:To>`)
	b.WriteString(fmt.Sprintf(`<wsa:Action>%s</wsa:Action>`, respAction))
	b.WriteString(fmt.Sprintf(`<wsa:MessageID>%s</wsa:MessageID>`, html.EscapeString(msgUUID)))
	b.WriteString(fmt.Sprintf(`<wsa:RelatesTo>%s</wsa:RelatesTo>`, html.EscapeString(relatesTo)))
	b.WriteString(`</soap:Header>`)
	b.WriteString(`<soap:Body>`)
	b.WriteString(`<wsx:Metadata>`)

	// Section 1: ThisModel
	b.WriteString(`<wsx:MetadataSection Dialect="http://schemas.xmlsoap.org/ws/2006/02/devprof/ThisModel">`)
	b.WriteString(`<wsdp:ThisModel>`)
	b.WriteString(`<wsdp:Manufacturer>GoShare</wsdp:Manufacturer>`)
	b.WriteString(`<wsdp:ModelName>GoShare SMB Server</wsdp:ModelName>`)
	b.WriteString(`<wsdp:ModelNumber>1</wsdp:ModelNumber>`)
	b.WriteString(`</wsdp:ThisModel>`)
	b.WriteString(`</wsx:MetadataSection>`)

	// Section 2: ThisDevice
	b.WriteString(`<wsx:MetadataSection Dialect="http://schemas.xmlsoap.org/ws/2006/02/devprof/ThisDevice">`)
	b.WriteString(`<wsdp:ThisDevice>`)
	b.WriteString(fmt.Sprintf(`<wsdp:FriendlyName>%s</wsdp:FriendlyName>`, html.EscapeString(cleanName)))
	b.WriteString(`<wsdp:FirmwareVersion>1.0</wsdp:FirmwareVersion>`)
	b.WriteString(`<wsdp:SerialNumber>1</wsdp:SerialNumber>`)
	b.WriteString(`</wsdp:ThisDevice>`)
	b.WriteString(`</wsx:MetadataSection>`)

	// Section 3: Relationship (pub:Computer HOST entry for Windows Network Explorer)
	b.WriteString(`<wsx:MetadataSection Dialect="http://schemas.xmlsoap.org/ws/2006/02/devprof/Relationship">`)
	b.WriteString(`<wsdp:Relationship Type="http://schemas.xmlsoap.org/ws/2006/02/devprof/host">`)
	b.WriteString(`<wsdp:Host>`)
	b.WriteString(fmt.Sprintf(`<wsa:EndpointReference><wsa:Address>%s</wsa:Address></wsa:EndpointReference>`, html.EscapeString(endpoint)))
	b.WriteString(`<wsdp:Types>pub:Computer</wsdp:Types>`)
	b.WriteString(fmt.Sprintf(`<wsdp:ServiceId>%s</wsdp:ServiceId>`, html.EscapeString(endpoint)))
	b.WriteString(fmt.Sprintf(`<pub:Computer>%s/Workgroup:%s</pub:Computer>`, html.EscapeString(cleanName), html.EscapeString(wg)))
	b.WriteString(`</wsdp:Host>`)
	b.WriteString(`</wsdp:Relationship>`)
	b.WriteString(`</wsx:MetadataSection>`)

	b.WriteString(`</wsx:Metadata>`)
	b.WriteString(`</soap:Body>`)
	b.WriteString(`</soap:Envelope>`)
	return b.String()
}
