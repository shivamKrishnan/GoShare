package sharebridge

import (
	"goshare/sharebridge/smbbridge"
)

// SmbEventListener is an interface that Android Kotlin can implement
// to receive real-time, verbose SMB server logs and events.
type SmbEventListener interface {
	OnSmbLog(message string)
}

// SetSMBEventListener registers a callback interface for real-time SMB server logs and events.
func SetSMBEventListener(listener SmbEventListener) {
	smbbridge.SetEventListener(listener)
}

// StartSMBServer starts the embedded SMB2/3 server on the specified port.
func StartSMBServer(port int, localPath string, username string, password string) error {
	return smbbridge.StartServer(port, localPath, username, password)
}

// StartSMBServerWithDiscovery starts the embedded SMB2/3 server with custom advertised name.
func StartSMBServerWithDiscovery(port int, localPath string, username string, password string, serverName string) error {
	return smbbridge.StartServerWithDiscovery(port, localPath, username, password, serverName)
}

// StopSMBServer cleanly stops the embedded SMB2/3 server and discovery.
func StopSMBServer() error {
	return smbbridge.StopServer()
}

// IsSMBServerRunning checks if the embedded SMB2/3 server is currently active.
func IsSMBServerRunning() bool {
	return smbbridge.IsServerRunning()
}

// SetSMBServerName sets the broadcast network name for discovery (e.g. "ANDROID-SMB").
func SetSMBServerName(name string) {
	smbbridge.SetServerName(name)
}

// SetSMBShareName sets the primary SMB share name (e.g. "share").
func SetSMBShareName(name string) {
	smbbridge.SetShareName(name)
}

// SetSMBWorkgroup sets the SMB/WS-Discovery workgroup name (e.g. "WORKGROUP").
func SetSMBWorkgroup(workgroup string) {
	smbbridge.SetWorkgroup(workgroup)
}

// SetSMBDiscoveryEnabled enables or disables mDNS and WS-Discovery.
func SetSMBDiscoveryEnabled(enabled bool) {
	smbbridge.SetDiscoveryEnabled(enabled)
}

// SetSMBLocalAddresses passes platform-resolved LAN IPv4 addresses/CIDRs (e.g., "wlan0=192.168.1.13/24")
// so SMB discovery works on Android 11+ where Go net.Interfaces() is restricted by SELinux.
func SetSMBLocalAddresses(addrsCsv string) {
	smbbridge.SetLocalAddresses(addrsCsv)
}

// RefreshSMBDiscovery updates local LAN addresses and re-announces SMB discovery without
// restarting the running SMB TCP server or breaking active sessions.
func RefreshSMBDiscovery(addrsCsv string) {
	smbbridge.RefreshNetwork(addrsCsv)
}
