package smbbridge

import (
	"fmt"
	"strings"
	"sync"

	log "github.com/sirupsen/logrus"
)

// DiscoveryManager coordinates network discovery over mDNS (Bonjour/Avahi),
// WS-Discovery (Windows Network Discovery), LLMNR, and NetBIOS.
type DiscoveryManager struct {
	mu         sync.Mutex
	mdns       *mdnsServer
	wsd        *wsdServer
	llmnr      *llmnrServer
	netbios    *netbiosServer
	running    bool
	serverName string
	workgroup  string
	smbPort    int
}

// defaultDiscovery is the singleton DiscoveryManager instance for Gomobile exports.
var (
	defaultDiscoveryLock sync.Mutex
	defaultDiscovery     = NewDiscoveryManager()
)

// NewDiscoveryManager constructs a new, unstarted DiscoveryManager.
func NewDiscoveryManager() *DiscoveryManager {
	return &DiscoveryManager{
		mdns:       newMDNSServer(),
		wsd:        newWSDServer(),
		llmnr:      newLLMNRServer(),
		netbios:    newNetBIOSServer(),
		serverName: "Android-SMB",
		workgroup:  "WORKGROUP",
	}
}

// Start launches mDNS, WS-Discovery, LLMNR, and NetBIOS services for advertising the SMB server.
// - serverName: Host / device name advertised on the network (e.g. "Android-SMB").
// - workgroup: Windows workgroup name (e.g. "WORKGROUP").
// - smbPort: TCP port where SMB is bound (e.g. 4450 or 445).
func (d *DiscoveryManager) Start(serverName, workgroup string, smbPort int) error {
	d.mu.Lock()
	defer d.mu.Unlock()

	if d.running {
		return fmt.Errorf("discovery manager is already running")
	}

	if smbPort <= 0 || smbPort > 65535 {
		return fmt.Errorf("invalid smbPort %d: must be between 1 and 65535", smbPort)
	}

	if strings.TrimSpace(serverName) != "" {
		d.serverName = strings.TrimSpace(serverName)
	}
	if strings.TrimSpace(workgroup) != "" {
		d.workgroup = strings.TrimSpace(workgroup)
	}
	d.smbPort = smbPort

	log.Infof("[Discovery] Starting discovery services for %q (Workgroup: %q, Port: %d)",
		d.serverName, d.workgroup, d.smbPort)

	var activeProtocols []string
	var startErrors []string

	// 1. Start mDNS advertisement (_smb._tcp.local) on port 5353
	if err := d.mdns.start(d.serverName, d.smbPort); err != nil {
		log.Warnf("[Discovery] Failed to start mDNS service: %v", err)
		startErrors = append(startErrors, fmt.Sprintf("mDNS: %v", err))
	} else {
		activeProtocols = append(activeProtocols, "mDNS:5353")
	}

	// 2. Start WS-Discovery (WSD / Windows Network Discovery) on port 3702
	if err := d.wsd.start(d.serverName, d.workgroup, d.smbPort); err != nil {
		log.Warnf("[Discovery] Failed to start WS-Discovery service: %v", err)
		startErrors = append(startErrors, fmt.Sprintf("WSD: %v", err))
	} else {
		activeProtocols = append(activeProtocols, "WSD:3702")
	}

	// 3. Start LLMNR (Link-Local Multicast Name Resolution) on port 5355
	if err := d.llmnr.start(d.serverName); err != nil {
		log.Warnf("[Discovery] Failed to start LLMNR service: %v", err)
		startErrors = append(startErrors, fmt.Sprintf("LLMNR: %v", err))
	} else {
		activeProtocols = append(activeProtocols, "LLMNR:5355")
	}

	// 4. Start NetBIOS Name Service on port 137 (optional, active on root/capable systems)
	if err := d.netbios.start(d.serverName, d.smbPort); err != nil {
		log.Infof("[Discovery] NetBIOS responder disabled (non-root): %v", err)
	} else {
		activeProtocols = append(activeProtocols, "NetBIOS:137")
	}

	if len(activeProtocols) == 0 {
		return fmt.Errorf("all discovery services failed to bind (%s)", strings.Join(startErrors, "; "))
	}

	lanIPs := getAllLocalIPv4s()
	var ipStrings []string
	for _, ip := range lanIPs {
		ipStrings = append(ipStrings, ip.String())
	}
	LogEvent(fmt.Sprintf("📡 [Discovery] Active [%s] on LAN IPs [%s]",
		strings.Join(activeProtocols, ", "), strings.Join(ipStrings, ", ")))

	d.running = true
	return nil
}

// RefreshNetwork re-joins multicast groups on newly active LAN interfaces and
// broadcasts fresh mDNS/WSD/NetBIOS announcements without stopping or sending Goodbye/Bye.
func (d *DiscoveryManager) RefreshNetwork() {
	d.mu.Lock()
	if !d.running {
		d.mu.Unlock()
		return
	}
	mdns := d.mdns
	wsd := d.wsd
	llmnr := d.llmnr
	netbios := d.netbios
	d.mu.Unlock()

	if mdns != nil {
		mdns.refreshNetwork()
	}
	if wsd != nil {
		wsd.refreshNetwork()
	}
	if llmnr != nil {
		llmnr.refreshNetwork()
	}
	if netbios != nil {
		netbios.refreshNetwork()
	}

	lanIPs := getAllLocalIPv4s()
	var ipStrings []string
	for _, ip := range lanIPs {
		ipStrings = append(ipStrings, ip.String())
	}
	LogEvent(fmt.Sprintf("[VERBOSE] 📡 [Discovery] Refreshed announcements on LAN IPs [%s]", strings.Join(ipStrings, ", ")))
}

// Stop cleanly terminates all discovery services.
func (d *DiscoveryManager) Stop() error {
	d.mu.Lock()
	defer d.mu.Unlock()

	if !d.running {
		return nil
	}

	log.Infof("[Discovery] Stopping discovery services...")

	if d.mdns != nil {
		d.mdns.stop()
	}
	if d.wsd != nil {
		d.wsd.stop()
	}
	if d.llmnr != nil {
		d.llmnr.stop()
	}
	if d.netbios != nil {
		d.netbios.stop()
	}

	d.running = false
	return nil
}

// IsRunning reports whether network discovery is active.
func (d *DiscoveryManager) IsRunning() bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.running
}

// SetServerName sets the server host name for subsequent advertisements.
func (d *DiscoveryManager) SetServerName(name string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if name != "" {
		d.serverName = name
	}
}

// GetServerName returns the configured server host name.
func (d *DiscoveryManager) GetServerName() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.serverName
}

// SetWorkgroup sets the workgroup name for subsequent advertisements.
func (d *DiscoveryManager) SetWorkgroup(workgroup string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if workgroup != "" {
		d.workgroup = workgroup
	}
}

// GetWorkgroup returns the configured workgroup name.
func (d *DiscoveryManager) GetWorkgroup() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.workgroup
}

// =============================================================================
// PACKAGE-LEVEL GOMOBILE EXPORTS
// =============================================================================

// StartDiscovery boots network discovery services on the default manager.
func StartDiscovery(name string, smbPort int) error {
	defaultDiscoveryLock.Lock()
	defer defaultDiscoveryLock.Unlock()
	return defaultDiscovery.Start(name, "WORKGROUP", smbPort)
}

// StopDiscovery stops the default network discovery services.
func StopDiscovery() error {
	defaultDiscoveryLock.Lock()
	defer defaultDiscoveryLock.Unlock()
	return defaultDiscovery.Stop()
}

// IsDiscoveryRunning reports if the default discovery manager is running.
func IsDiscoveryRunning() bool {
	defaultDiscoveryLock.Lock()
	defer defaultDiscoveryLock.Unlock()
	return defaultDiscovery.IsRunning()
}

// SetDiscoveryName sets the host name on the default discovery manager.
func SetDiscoveryName(name string) {
	defaultDiscoveryLock.Lock()
	defer defaultDiscoveryLock.Unlock()
	defaultDiscovery.SetServerName(name)
}

// GetDiscoveryName returns the host name on the default discovery manager.
func GetDiscoveryName() string {
	defaultDiscoveryLock.Lock()
	defer defaultDiscoveryLock.Unlock()
	return defaultDiscovery.GetServerName()
}

// SetDiscoveryWorkgroup sets the workgroup name on the default discovery manager.
func SetDiscoveryWorkgroup(workgroup string) {
	defaultDiscoveryLock.Lock()
	defer defaultDiscoveryLock.Unlock()
	defaultDiscovery.SetWorkgroup(workgroup)
}
