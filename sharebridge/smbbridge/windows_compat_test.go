package smbbridge

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/md5"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"
	"unicode/utf16"

	cloudsoda "github.com/cloudsoda/go-smb2"
	"golang.org/x/crypto/md4"
)

func readNetBIOSPacket(r io.Reader) ([]byte, error) {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return nil, err
	}
	n := int(hdr[1])<<16 | int(hdr[2])<<8 | int(hdr[3])
	buf := make([]byte, n)
	if _, err := io.ReadFull(r, buf); err != nil {
		return nil, err
	}
	return buf, nil
}

func writeNetBIOSPacket(w io.Writer, pkt []byte) error {
	hdr := [4]byte{0, byte(len(pkt) >> 16), byte(len(pkt) >> 8), byte(len(pkt))}
	if _, err := w.Write(hdr[:]); err != nil {
		return err
	}
	_, err := w.Write(pkt)
	return err
}

func encodeUTF16LE(s string) []byte {
	u := utf16.Encode([]rune(s))
	b := make([]byte, len(u)*2)
	for i, v := range u {
		binary.LittleEndian.PutUint16(b[2*i:], v)
	}
	return b
}

func buildWindowsNegotiatePkt() []byte {
	neg := make([]byte, 64+36+10+6+16+12)
	copy(neg[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(neg[4:6], 64)
	binary.LittleEndian.PutUint16(neg[12:14], 0) // NEGOTIATE
	binary.LittleEndian.PutUint16(neg[14:16], 1) // CreditRequest=1
	binary.LittleEndian.PutUint64(neg[24:32], 0) // MessageId=0

	body := neg[64:]
	binary.LittleEndian.PutUint16(body[0:2], 36)
	binary.LittleEndian.PutUint16(body[2:4], 5)
	binary.LittleEndian.PutUint16(body[4:6], 1)
	binary.LittleEndian.PutUint32(body[8:12], 0x7)
	dialects := []uint16{0x0202, 0x0210, 0x0300, 0x0302, 0x0311}
	for i, d := range dialects {
		binary.LittleEndian.PutUint16(body[36+2*i:], d)
	}
	binary.LittleEndian.PutUint32(body[28:32], 64+48)
	binary.LittleEndian.PutUint16(body[32:34], 2)

	c1 := make([]byte, 8+38)
	binary.LittleEndian.PutUint16(c1[0:2], 1)
	binary.LittleEndian.PutUint16(c1[2:4], 38)
	binary.LittleEndian.PutUint16(c1[8:10], 1)
	binary.LittleEndian.PutUint16(c1[10:12], 32)
	binary.LittleEndian.PutUint16(c1[12:14], 1)

	c2 := make([]byte, 8+6)
	binary.LittleEndian.PutUint16(c2[0:2], 2)
	binary.LittleEndian.PutUint16(c2[2:4], 6)
	binary.LittleEndian.PutUint16(c2[8:10], 2)
	binary.LittleEndian.PutUint16(c2[10:12], 2)
	binary.LittleEndian.PutUint16(c2[12:14], 1)

	pkt := make([]byte, 64+48+len(c1)+2+len(c2))
	copy(pkt, neg[:64+48])
	copy(pkt[64+48:], c1)
	copy(pkt[64+48+48:], c2)
	return pkt
}

func buildSMB21NegotiatePkt() []byte {
	pkt := make([]byte, 64+36+4)
	copy(pkt[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(pkt[4:6], 64)
	binary.LittleEndian.PutUint16(pkt[12:14], 0) // NEGOTIATE
	binary.LittleEndian.PutUint16(pkt[14:16], 1) // CreditRequest=1
	binary.LittleEndian.PutUint64(pkt[24:32], 0) // MessageId=0

	body := pkt[64:]
	binary.LittleEndian.PutUint16(body[0:2], 36)
	binary.LittleEndian.PutUint16(body[2:4], 2) // 2 dialects
	binary.LittleEndian.PutUint16(body[4:6], 1) // SigningEnabled
	binary.LittleEndian.PutUint32(body[8:12], 0x7)
	binary.LittleEndian.PutUint16(body[36:38], 0x0202)
	binary.LittleEndian.PutUint16(body[38:40], 0x0210)
	return pkt
}

func buildTreeConnectPacket(msgID, sessionID uint64, pathStr string) []byte {
	pathBytes := encodeUTF16LE(pathStr)
	pkt := make([]byte, 64+8+len(pathBytes))
	copy(pkt[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(pkt[4:6], 64)
	binary.LittleEndian.PutUint16(pkt[12:14], 3) // SMB2_TREE_CONNECT
	binary.LittleEndian.PutUint16(pkt[14:16], 1)
	binary.LittleEndian.PutUint64(pkt[24:32], msgID)
	binary.LittleEndian.PutUint64(pkt[40:48], sessionID)

	body := pkt[64:]
	binary.LittleEndian.PutUint16(body[0:2], 9)
	binary.LittleEndian.PutUint16(body[4:6], 64+8)
	binary.LittleEndian.PutUint16(body[6:8], uint16(len(pathBytes)))
	copy(body[8:], pathBytes)
	return pkt
}

func buildIoctlPacket(msgID, sessionID uint64, treeID, ctlCode uint32, fileID [16]byte) []byte {
	pkt := make([]byte, 64+56+1)
	copy(pkt[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(pkt[4:6], 64)
	binary.LittleEndian.PutUint16(pkt[12:14], 11) // SMB2_IOCTL
	binary.LittleEndian.PutUint16(pkt[14:16], 1)
	binary.LittleEndian.PutUint64(pkt[24:32], msgID)
	binary.LittleEndian.PutUint32(pkt[36:40], treeID)
	binary.LittleEndian.PutUint64(pkt[40:48], sessionID)

	body := pkt[64:]
	binary.LittleEndian.PutUint16(body[0:2], 57)
	binary.LittleEndian.PutUint32(body[4:8], ctlCode)
	copy(body[8:24], fileID[:])
	binary.LittleEndian.PutUint32(body[44:48], 65536) // MaxOutputResponse
	binary.LittleEndian.PutUint32(body[48:52], 1)     // SMB2_0_IOCTL_IS_FSCTL
	return pkt
}

func buildCreateRootDirPacket(msgID, sessionID uint64, treeID uint32) []byte {
	pkt := make([]byte, 64+56+1)
	copy(pkt[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(pkt[4:6], 64)
	binary.LittleEndian.PutUint16(pkt[12:14], 5) // SMB2_CREATE
	binary.LittleEndian.PutUint16(pkt[14:16], 1)
	binary.LittleEndian.PutUint64(pkt[24:32], msgID)
	binary.LittleEndian.PutUint32(pkt[36:40], treeID)
	binary.LittleEndian.PutUint64(pkt[40:48], sessionID)

	body := pkt[64:]
	binary.LittleEndian.PutUint16(body[0:2], 57)
	binary.LittleEndian.PutUint32(body[24:28], 0x00100081) // FILE_LIST_DIRECTORY | FILE_READ_ATTRIBUTES | SYNCHRONIZE
	binary.LittleEndian.PutUint32(body[32:36], 0x7)        // FILE_SHARE_READ|WRITE|DELETE
	binary.LittleEndian.PutUint32(body[36:40], 1)          // FILE_OPEN
	binary.LittleEndian.PutUint32(body[40:44], 1)          // FILE_DIRECTORY_FILE
	binary.LittleEndian.PutUint16(body[44:46], 64+56)      // NameOffset
	binary.LittleEndian.PutUint16(body[46:48], 0)          // NameLength (empty = root)
	return pkt
}

func buildChangeNotifyPacket(msgID, sessionID uint64, treeID uint32, fileID [16]byte) []byte {
	pkt := make([]byte, 64+32)
	copy(pkt[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(pkt[4:6], 64)
	binary.LittleEndian.PutUint16(pkt[12:14], 15) // SMB2_CHANGE_NOTIFY
	binary.LittleEndian.PutUint16(pkt[14:16], 1)
	binary.LittleEndian.PutUint64(pkt[24:32], msgID)
	binary.LittleEndian.PutUint32(pkt[36:40], treeID)
	binary.LittleEndian.PutUint64(pkt[40:48], sessionID)

	body := pkt[64:]
	binary.LittleEndian.PutUint16(body[0:2], 32)
	binary.LittleEndian.PutUint16(body[2:4], 1)     // WATCH_TREE
	binary.LittleEndian.PutUint32(body[4:8], 65536) // OutputBufferLength
	copy(body[8:24], fileID[:])
	binary.LittleEndian.PutUint32(body[24:28], 0x17) // CompletionFilter
	return pkt
}

func buildSessionSetupPacket(msgID, sessionID uint64, secBuf []byte) []byte {
	ss := make([]byte, 64+24+len(secBuf))
	copy(ss[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(ss[4:6], 64)
	binary.LittleEndian.PutUint16(ss[12:14], 1) // SESSION_SETUP
	binary.LittleEndian.PutUint16(ss[14:16], 1) // CreditRequest=1
	binary.LittleEndian.PutUint64(ss[24:32], msgID)
	binary.LittleEndian.PutUint64(ss[40:48], sessionID)
	ssBody := ss[64:]
	binary.LittleEndian.PutUint16(ssBody[0:2], 25)
	ssBody[3] = 1
	binary.LittleEndian.PutUint32(ssBody[4:8], 1)
	binary.LittleEndian.PutUint16(ssBody[12:14], 64+24)
	binary.LittleEndian.PutUint16(ssBody[14:16], uint16(len(secBuf)))
	copy(ssBody[24:], secBuf)
	return ss
}

func derLen(n int) []byte {
	if n < 128 {
		return []byte{byte(n)}
	}
	if n < 256 {
		return []byte{0x81, byte(n)}
	}
	return []byte{0x82, byte(n >> 8), byte(n)}
}

func derTLV(tag byte, val []byte) []byte {
	out := []byte{tag}
	out = append(out, derLen(len(val))...)
	return append(out, val...)
}

func wrapSpnegoInitNTLM(ntlmNeg []byte) []byte {
	mechTypes := []byte{0xa0, 0x0e, 0x30, 0x0c, 0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, 0x82, 0x37, 0x02, 0x02, 0x0a}
	mechTok := derTLV(0xa2, derTLV(0x04, ntlmNeg))
	seq := derTLV(0x30, append(mechTypes, mechTok...))
	inner := derTLV(0xa0, seq)
	oid := []byte{0x06, 0x06, 0x2b, 0x06, 0x01, 0x05, 0x05, 0x02}
	return derTLV(0x60, append(oid, inner...))
}

// wrapSpnegoRespOmittedMech builds a step-3 SPNEGO NegTokenResp WITHOUT SupportedMech
// (exact Windows SSPI encoding when completing NTLM SessionSetup).
func wrapSpnegoRespOmittedMech(ntlmAuth []byte) []byte {
	negState := []byte{0xa0, 0x03, 0x0a, 0x01, 0x01} // accept-incomplete (standard step 3)
	respTok := derTLV(0xa2, derTLV(0x04, ntlmAuth))
	seq := derTLV(0x30, append(negState, respTok...))
	return derTLV(0xa1, seq)
}

func buildNTLMv2Authenticate(serverChallenge []byte, targetInfo []byte, user, domain, workstation, password string) []byte {
	// NTOWFv2 = HMAC-MD5(MD4(UTF16LE(password)), UTF16LE(upper(user) + domain))
	m4 := md4.New()
	m4.Write(encodeUTF16LE(password))
	ntHash := m4.Sum(nil)

	hm := hmac.New(md5.New, ntHash)
	hm.Write(encodeUTF16LE(stringsUpper(user) + domain))
	responseKeyNT := hm.Sum(nil)

	var clientChall [8]byte
	_, _ = rand.Read(clientChall[:])

	temp := make([]byte, 28+len(targetInfo)+4)
	temp[0], temp[1] = 0x01, 0x01
	// timestamp at temp[8:16]
	ft := uint64(time.Now().UnixNano()/100 + 116444736000000000)
	binary.LittleEndian.PutUint64(temp[8:16], ft)
	copy(temp[16:24], clientChall[:])
	copy(temp[28:], targetInfo)

	hm2 := hmac.New(md5.New, responseKeyNT)
	hm2.Write(serverChallenge)
	hm2.Write(temp)
	ntProofStr := hm2.Sum(nil)

	ntResp := append(ntProofStr, temp...)

	userB := encodeUTF16LE(user)
	domB := encodeUTF16LE(domain)
	wsB := encodeUTF16LE(workstation)
	lmResp := make([]byte, 24)

	headerLen := 64 // no version or 88 with version
	domOff := headerLen
	userOff := domOff + len(domB)
	wsOff := userOff + len(userB)
	lmOff := wsOff + len(wsB)
	ntOff := lmOff + len(lmResp)
	sessOff := ntOff + len(ntResp)

	msg := make([]byte, sessOff)
	copy(msg[0:8], "NTLMSSP\x00")
	binary.LittleEndian.PutUint32(msg[8:12], 3) // NtLmAuthenticate
	// LmChallengeResponseFields
	binary.LittleEndian.PutUint16(msg[12:14], uint16(len(lmResp)))
	binary.LittleEndian.PutUint16(msg[14:16], uint16(len(lmResp)))
	binary.LittleEndian.PutUint32(msg[16:20], uint32(lmOff))
	// NtChallengeResponseFields
	binary.LittleEndian.PutUint16(msg[20:22], uint16(len(ntResp)))
	binary.LittleEndian.PutUint16(msg[22:24], uint16(len(ntResp)))
	binary.LittleEndian.PutUint32(msg[24:28], uint32(ntOff))
	// DomainNameFields
	binary.LittleEndian.PutUint16(msg[28:30], uint16(len(domB)))
	binary.LittleEndian.PutUint16(msg[30:32], uint16(len(domB)))
	binary.LittleEndian.PutUint32(msg[32:36], uint32(domOff))
	// UserNameFields
	binary.LittleEndian.PutUint16(msg[36:38], uint16(len(userB)))
	binary.LittleEndian.PutUint16(msg[38:40], uint16(len(userB)))
	binary.LittleEndian.PutUint32(msg[40:44], uint32(userOff))
	// WorkstationFields
	binary.LittleEndian.PutUint16(msg[44:46], uint16(len(wsB)))
	binary.LittleEndian.PutUint16(msg[46:48], uint16(len(wsB)))
	binary.LittleEndian.PutUint32(msg[48:52], uint32(wsOff))
	// EncryptedRandomSessionKeyFields (empty, offset at end)
	binary.LittleEndian.PutUint32(msg[56:60], uint32(sessOff))
	// NegotiateFlags (NTLMSSP_NEGOTIATE_UNICODE | EXTENDED_SESSIONSECURITY | 128 | 56)
	binary.LittleEndian.PutUint32(msg[60:64], 0xe2088205)

	copy(msg[domOff:], domB)
	copy(msg[userOff:], userB)
	copy(msg[wsOff:], wsB)
	copy(msg[lmOff:], lmResp)
	copy(msg[ntOff:], ntResp)
	return msg
}

func stringsUpper(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'a' && c <= 'z' {
			b[i] = c - ('a' - 'A')
		}
	}
	return string(b)
}

func TestCloudsodaClientBaseline(t *testing.T) {
	tempDir := t.TempDir()
	sub := filepath.Join(tempDir, "sub")
	if err := os.MkdirAll(sub, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(sub, "hello.txt"), []byte("world"), 0644); err != nil {
		t.Fatal(err)
	}

	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "secret123", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	d := &cloudsoda.Dialer{
		Initiator: &cloudsoda.NTLMInitiator{
			User:     "admin",
			Password: "secret123",
		},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	s, err := d.Dial(ctx, addr)
	if err != nil {
		t.Fatalf("cloudsoda Dial failed: %v", err)
	}
	defer s.Logoff()

	share, err := s.Mount("share")
	if err != nil {
		t.Fatalf("Mount failed: %v", err)
	}
	defer share.Umount()

	entries, err := share.ReadDir("sub")
	if err != nil {
		t.Fatalf("ReadDir failed: %v", err)
	}
	if len(entries) != 1 || entries[0].Name() != "hello.txt" {
		t.Fatalf("unexpected entries: %+v", entries)
	}
}

func TestRawWindowsHandshakeWireFormat(t *testing.T) {
	tempDir := t.TempDir()
	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	srv.SetWorkgroup("WORKGROUP")
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "secret123", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	conn, err := net.DialTimeout("tcp", addr, 3*time.Second)
	if err != nil {
		t.Fatalf("dial failed: %v", err)
	}
	defer conn.Close()

	if err := writeNetBIOSPacket(conn, buildWindowsNegotiatePkt()); err != nil {
		t.Fatal(err)
	}
	negResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("NegotiateResponse len=%d:\n%s", len(negResp), hex.Dump(negResp))

	// Send SessionSetup #1 with SPNEGO NegTokenInit wrapping NTLMSSP_NEGOTIATE (Windows 10/11 flags: 0xe2088297)
	ntlmNeg := make([]byte, 40)
	copy(ntlmNeg[:8], "NTLMSSP\x00")
	binary.LittleEndian.PutUint32(ntlmNeg[8:12], 1)           // NtLmNegotiate
	binary.LittleEndian.PutUint32(ntlmNeg[12:16], 0xe2088297) // Windows SSPI NTLMSSP flags
	ntlmNeg[32], ntlmNeg[33], ntlmNeg[39] = 10, 0, 15

	spnegoInit := wrapSpnegoInitNTLM(ntlmNeg)
	ss := buildSessionSetupPacket(1, 0, spnegoInit)

	if err := writeNetBIOSPacket(conn, ss); err != nil {
		t.Fatal(err)
	}
	ssResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatal(err)
	}
	t.Logf("SessionSetupResponse len=%d:\n%s", len(ssResp), hex.Dump(ssResp))

	status := binary.LittleEndian.Uint32(ssResp[8:12])
	if status != 0xc0000016 { // STATUS_MORE_PROCESSING_REQUIRED
		t.Fatalf("expected STATUS_MORE_PROCESSING_REQUIRED (0xc0000016), got 0x%08x", status)
	}

	secOff := binary.LittleEndian.Uint16(ssResp[64+4 : 64+6])
	secLen := binary.LittleEndian.Uint16(ssResp[64+6 : 64+8])
	secBuf := ssResp[secOff : secOff+secLen]
	t.Logf("SecurityBuffer len=%d:\n%s", len(secBuf), hex.Dump(secBuf))

	idx := bytes.Index(secBuf, []byte("NTLMSSP\x00"))
	if idx < 0 {
		t.Fatalf("missing NTLMSSP in response token")
	}
	cmsg := secBuf[idx:]
	tnLen := binary.LittleEndian.Uint16(cmsg[12:14])
	tnOff := binary.LittleEndian.Uint32(cmsg[16:20])
	cFlags := binary.LittleEndian.Uint32(cmsg[20:24])
	tiLen := binary.LittleEndian.Uint16(cmsg[40:42])
	tiOff := binary.LittleEndian.Uint32(cmsg[44:48])
	t.Logf("NTLM Challenge len=%d flags=0x%08x TargetName(len=%d off=%d) TargetInfo(len=%d off=%d)",
		len(cmsg), cFlags, tnLen, tnOff, tiLen, tiOff)

	// Assert MS-NLMP wire conformance required by Windows SSPI
	if (cFlags & 0x00020000) == 0 {
		t.Fatalf("expected NTLMSSP_TARGET_TYPE_SERVER (0x00020000) set in Challenge flags, got 0x%08x", cFlags)
	}
	if tnLen == 0 || tnOff < 56 {
		t.Fatalf("invalid Challenge TargetName (len=%d off=%d)", tnLen, tnOff)
	}
	if tiLen == 0 || tiOff != tnOff+uint32(tnLen) {
		t.Fatalf("invalid/overlapping TargetInfo offset (tiOff=%d, expected=%d)", tiOff, tnOff+uint32(tnLen))
	}
	if len(cmsg) != int(tiOff)+int(tiLen) {
		t.Fatalf("NTLM Challenge trailing padding/mismatch: got len=%d, expected %d", len(cmsg), int(tiOff)+int(tiLen))
	}

	// Parse AV pairs in TargetInfo
	avSeen := map[uint16]bool{}
	pos := int(tiOff)
	for pos+4 <= len(cmsg) {
		avID := binary.LittleEndian.Uint16(cmsg[pos : pos+2])
		avLen := int(binary.LittleEndian.Uint16(cmsg[pos+2 : pos+4]))
		pos += 4
		if avID == 0 {
			avSeen[0] = true
			break
		}
		if pos+avLen > len(cmsg) {
			t.Fatalf("truncated AV pair id=%d len=%d", avID, avLen)
		}
		avSeen[avID] = true
		pos += avLen
	}
	for _, reqAV := range []uint16{0, 1, 2, 3, 4, 7} {
		if !avSeen[reqAV] {
			t.Fatalf("missing required AV_PAIR id %d in Challenge TargetInfo (seen: %v)", reqAV, avSeen)
		}
	}
}

func TestWindowsOmittedSupportedMechAuthAndWrongPasswordRetry(t *testing.T) {
	tempDir := t.TempDir()
	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "secret123", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	conn, err := net.DialTimeout("tcp", addr, 3*time.Second)
	if err != nil {
		t.Fatalf("dial failed: %v", err)
	}
	defer conn.Close()

	// 1. Negotiate
	if err := writeNetBIOSPacket(conn, buildWindowsNegotiatePkt()); err != nil {
		t.Fatal(err)
	}
	if _, err := readNetBIOSPacket(conn); err != nil {
		t.Fatal(err)
	}

	doChallenge := func(msgID, sessID uint64) (uint64, []byte, []byte) {
		ntlmNeg := make([]byte, 40)
		copy(ntlmNeg[:8], "NTLMSSP\x00")
		binary.LittleEndian.PutUint32(ntlmNeg[8:12], 1)
		binary.LittleEndian.PutUint32(ntlmNeg[12:16], 0xe2088297)
		ss1 := buildSessionSetupPacket(msgID, sessID, wrapSpnegoInitNTLM(ntlmNeg))
		if err := writeNetBIOSPacket(conn, ss1); err != nil {
			t.Fatal(err)
		}
		resp, err := readNetBIOSPacket(conn)
		if err != nil {
			t.Fatal(err)
		}
		newSessID := binary.LittleEndian.Uint64(resp[40:48])
		secOff := binary.LittleEndian.Uint16(resp[64+4 : 64+6])
		secLen := binary.LittleEndian.Uint16(resp[64+6 : 64+8])
		secBuf := resp[secOff : secOff+secLen]
		idx := bytes.Index(secBuf, []byte("NTLMSSP\x00"))
		cmsg := secBuf[idx:]
		challenge := append([]byte(nil), cmsg[24:32]...)
		tiLen := binary.LittleEndian.Uint16(cmsg[40:42])
		tiOff := binary.LittleEndian.Uint32(cmsg[44:48])
		targetInfo := append([]byte(nil), cmsg[tiOff:tiOff+uint32(tiLen)]...)
		return newSessID, challenge, targetInfo
	}

	// 2. Attempt wrong password with Windows step-3 NegTokenResp (SupportedMech OMITTED)
	sessID, challenge, targetInfo := doChallenge(1, 0)
	badAuth := buildNTLMv2Authenticate(challenge, targetInfo, "admin", "WORKGROUP", "WIN11-PC", "wrongpass")
	ssBad := buildSessionSetupPacket(2, sessID, wrapSpnegoRespOmittedMech(badAuth))
	if err := writeNetBIOSPacket(conn, ssBad); err != nil {
		t.Fatal(err)
	}
	badResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatalf("expected STATUS_LOGON_FAILURE without TCP drop, got err: %v", err)
	}
	badStatus := binary.LittleEndian.Uint32(badResp[8:12])
	if badStatus != 0xc000006d { // STATUS_LOGON_FAILURE
		t.Fatalf("expected STATUS_LOGON_FAILURE (0xc000006d), got 0x%08x", badStatus)
	}

	// 3. Re-authenticate on SAME TCP connection with right password (omitted SupportedMech)
	sessID2, challenge2, targetInfo2 := doChallenge(3, 0)
	goodAuth := buildNTLMv2Authenticate(challenge2, targetInfo2, "admin", "WORKGROUP", "WIN11-PC", "secret123")
	ssGood := buildSessionSetupPacket(4, sessID2, wrapSpnegoRespOmittedMech(goodAuth))
	if err := writeNetBIOSPacket(conn, ssGood); err != nil {
		t.Fatal(err)
	}
	goodResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatalf("valid auth failed after retry: %v", err)
	}
	goodStatus := binary.LittleEndian.Uint32(goodResp[8:12])
	if goodStatus != 0x00000000 {
		t.Fatalf("expected STATUS_SUCCESS (0x00000000), got 0x%08x", goodStatus)
	}
}

func TestSMB311MultiHashAlgorithmNegotiate(t *testing.T) {
	tempDir := t.TempDir()
	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "secret123", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	conn, err := net.DialTimeout("tcp", addr, 3*time.Second)
	if err != nil {
		t.Fatalf("dial failed: %v", err)
	}
	defer conn.Close()

	// Build SMB 3.1.1 NEGOTIATE offering 2 HashAlgorithms (SHA512=1, plus 2nd id=2)
	body := make([]byte, 36+10+6+48)
	binary.LittleEndian.PutUint16(body[0:2], 36)
	binary.LittleEndian.PutUint16(body[2:4], 5)
	binary.LittleEndian.PutUint16(body[4:6], 1)
	binary.LittleEndian.PutUint32(body[8:12], 0x7)
	binary.LittleEndian.PutUint32(body[28:32], 64+48) // NegotiateContextOffset
	binary.LittleEndian.PutUint16(body[32:34], 1)     // NegotiateContextCount
	for i, d := range []uint16{0x0202, 0x0210, 0x0300, 0x0302, 0x0311} {
		binary.LittleEndian.PutUint16(body[36+2*i:], d)
	}
	cOff := 48
	binary.LittleEndian.PutUint16(body[cOff:cOff+2], 1)    // SMB2_PREAUTH_INTEGRITY_CAPABILITIES
	binary.LittleEndian.PutUint16(body[cOff+2:cOff+4], 40) // DataLength: 4 + 2*2 + 32
	binary.LittleEndian.PutUint16(body[cOff+8:cOff+10], 2) // HashAlgorithmCount = 2
	binary.LittleEndian.PutUint16(body[cOff+10:cOff+12], 32)
	binary.LittleEndian.PutUint16(body[cOff+12:cOff+14], 0x0002) // non-preferred first
	binary.LittleEndian.PutUint16(body[cOff+14:cOff+16], 0x0001) // SHA512 second

	pkt := make([]byte, 64+len(body))
	copy(pkt[0:4], []byte{0xfe, 'S', 'M', 'B'})
	binary.LittleEndian.PutUint16(pkt[4:6], 64)
	binary.LittleEndian.PutUint16(pkt[12:14], 0)
	binary.LittleEndian.PutUint16(pkt[14:16], 1)
	copy(pkt[64:], body)

	if err := writeNetBIOSPacket(conn, pkt); err != nil {
		t.Fatal(err)
	}
	negResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatalf("multi-hash negotiate failed: %v", err)
	}
	status := binary.LittleEndian.Uint32(negResp[8:12])
	dialect := binary.LittleEndian.Uint16(negResp[64+4 : 64+6])
	if status != 0 || dialect != 0x0311 {
		t.Fatalf("expected STATUS_SUCCESS & dialect 0x0311, got status=0x%08x dialect=0x%04x", status, dialect)
	}
}

func TestWindowsIPCIoctlAndFileTreeNoSocketDrop(t *testing.T) {
	tempDir := t.TempDir()
	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "", "", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	conn, err := net.DialTimeout("tcp", addr, 3*time.Second)
	if err != nil {
		t.Fatalf("dial failed: %v", err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(5 * time.Second))

	// 1. Negotiate SMB 2.1
	if err := writeNetBIOSPacket(conn, buildSMB21NegotiatePkt()); err != nil {
		t.Fatal(err)
	}
	if resp, err := readNetBIOSPacket(conn); err != nil || binary.LittleEndian.Uint32(resp[8:12]) != 0 {
		t.Fatalf("negotiate failed: respErr=%v", err)
	}

	// 2. Guest/NTLM handshake
	ntlmNeg := make([]byte, 40)
	copy(ntlmNeg[:8], "NTLMSSP\x00")
	binary.LittleEndian.PutUint32(ntlmNeg[8:12], 1)
	binary.LittleEndian.PutUint32(ntlmNeg[12:16], 0xe2088297)
	if err := writeNetBIOSPacket(conn, buildSessionSetupPacket(1, 0, wrapSpnegoInitNTLM(ntlmNeg))); err != nil {
		t.Fatal(err)
	}
	ss1Resp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatal(err)
	}
	sessID := binary.LittleEndian.Uint64(ss1Resp[40:48])
	secOff := binary.LittleEndian.Uint16(ss1Resp[64+4 : 64+6])
	secLen := binary.LittleEndian.Uint16(ss1Resp[64+6 : 64+8])
	secBuf := ss1Resp[secOff : secOff+secLen]
	idx := bytes.Index(secBuf, []byte("NTLMSSP\x00"))
	cmsg := secBuf[idx:]
	challenge := append([]byte(nil), cmsg[24:32]...)
	tiLen := binary.LittleEndian.Uint16(cmsg[40:42])
	tiOff := binary.LittleEndian.Uint32(cmsg[44:48])
	targetInfo := append([]byte(nil), cmsg[tiOff:tiOff+uint32(tiLen)]...)

	auth := buildNTLMv2Authenticate(challenge, targetInfo, "", "WORKGROUP", "WIN11-PC", "")
	if err := writeNetBIOSPacket(conn, buildSessionSetupPacket(2, sessID, wrapSpnegoRespOmittedMech(auth))); err != nil {
		t.Fatal(err)
	}
	ss2Resp, err := readNetBIOSPacket(conn)
	if err != nil || binary.LittleEndian.Uint32(ss2Resp[8:12]) != 0 {
		t.Fatalf("guest session setup failed: err=%v", err)
	}

	// 3. TreeConnect to lowercase \\GOSHARE-SMB\ipc$
	if err := writeNetBIOSPacket(conn, buildTreeConnectPacket(3, sessID, `\\GOSHARE-SMB\ipc$`)); err != nil {
		t.Fatal(err)
	}
	ipcResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatal(err)
	}
	if st := binary.LittleEndian.Uint32(ipcResp[8:12]); st != 0 {
		t.Fatalf("lowercase ipc$ TreeConnect failed with status 0x%08x", st)
	}
	ipcTreeID := binary.LittleEndian.Uint32(ipcResp[36:40])

	// 4. Send FSCTL_DFS_GET_REFERRALS_EX, FSCTL_QUERY_NETWORK_INTERFACE_INFO, and 606820 (0x94264) on IPC$
	var zeroFID [16]byte
	for i, tc := range []struct {
		name       string
		ctlCode    uint32
		wantStatus uint32
	}{
		{"FSCTL_DFS_GET_REFERRALS_EX", 0x000601B0, 0xc000019c},
		{"FSCTL_QUERY_NETWORK_INTERFACE_INFO", 0x001401FC, 0xc00000bb},
		{"FSCTL_606820", 606820, 0xc00000bb},
	} {
		msgID := uint64(4 + i)
		if err := writeNetBIOSPacket(conn, buildIoctlPacket(msgID, sessID, ipcTreeID, tc.ctlCode, zeroFID)); err != nil {
			t.Fatal(err)
		}
		resp, err := readNetBIOSPacket(conn)
		if err != nil {
			t.Fatalf("%s on IPC$ dropped TCP socket: %v", tc.name, err)
		}
		if got := binary.LittleEndian.Uint32(resp[8:12]); got != tc.wantStatus {
			t.Fatalf("%s on IPC$: expected status 0x%08x, got 0x%08x", tc.name, tc.wantStatus, got)
		}
	}

	// 5. TreeConnect to \\GOSHARE-SMB\share on SAME TCP connection (must still be alive!)
	if err := writeNetBIOSPacket(conn, buildTreeConnectPacket(7, sessID, `\\GOSHARE-SMB\share`)); err != nil {
		t.Fatal(err)
	}
	shareResp, err := readNetBIOSPacket(conn)
	if err != nil {
		t.Fatalf("TreeConnect to share failed after IPC$ ioctls: %v", err)
	}
	if st := binary.LittleEndian.Uint32(shareResp[8:12]); st != 0 {
		t.Fatalf("TreeConnect share status=0x%08x", st)
	}
	shareTreeID := binary.LittleEndian.Uint32(shareResp[36:40])

	// 6. Send FSCTL_QUERY_NETWORK_INTERFACE_INFO & 606820 on fileTree -> both must return STATUS_NOT_SUPPORTED (0xc00000bb)
	for i, ctlCode := range []uint32{0x001401FC, 606820} {
		msgID := uint64(8 + i)
		if err := writeNetBIOSPacket(conn, buildIoctlPacket(msgID, sessID, shareTreeID, ctlCode, zeroFID)); err != nil {
			t.Fatal(err)
		}
		resp, err := readNetBIOSPacket(conn)
		if err != nil {
			t.Fatalf("fileTree ioctl 0x%x dropped connection: %v", ctlCode, err)
		}
		if got := binary.LittleEndian.Uint32(resp[8:12]); got != 0xc00000bb {
			t.Fatalf("fileTree ioctl 0x%x: expected STATUS_NOT_SUPPORTED (0xc00000bb), got 0x%08x", ctlCode, got)
		}
	}

	// 7. Open root dir & send SMB2_CHANGE_NOTIFY -> must return STATUS_NOT_SUPPORTED immediately (<1s, no 5s stall!)
	if err := writeNetBIOSPacket(conn, buildCreateRootDirPacket(10, sessID, shareTreeID)); err != nil {
		t.Fatal(err)
	}
	createResp, err := readNetBIOSPacket(conn)
	if err != nil || binary.LittleEndian.Uint32(createResp[8:12]) != 0 {
		t.Fatalf("create root dir failed: err=%v", err)
	}
	var rootFID [16]byte
	copy(rootFID[:], createResp[64+64:64+80])

	start := time.Now()
	if err := writeNetBIOSPacket(conn, buildChangeNotifyPacket(11, sessID, shareTreeID, rootFID)); err != nil {
		t.Fatal(err)
	}
	cnResp, err := readNetBIOSPacket(conn)
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("ChangeNotify read failed: %v", err)
	}
	if got := binary.LittleEndian.Uint32(cnResp[8:12]); got != 0xc00000bb {
		t.Fatalf("expected ChangeNotify STATUS_NOT_SUPPORTED (0xc00000bb), got 0x%08x", got)
	}
	if elapsed > time.Second {
		t.Fatalf("ChangeNotify stalled for %v (expected < 1s)", elapsed)
	}
}

func TestDiscoveryRefreshNetworkAndSelfIPGuard(t *testing.T) {
	defer SetLocalAddresses("")

	tempDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(tempDir, "roam.txt"), []byte("roam-ok"), 0644); err != nil {
		t.Fatal(err)
	}

	srv := NewServer()
	srv.SetDiscoveryEnabled(true)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "secret123", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	uuidBefore := srv.discovery.wsd.endpointUUID
	expectedUUID := deterministicEndpointUUID("GOSHARE-SMB")
	if uuidBefore == "" || uuidBefore != expectedUUID {
		t.Fatalf("expected deterministic WSD endpoint UUID %q, got %q", expectedUUID, uuidBefore)
	}

	// Simulate Wi-Fi repeater switches via RefreshNetwork (must NOT drop server or change endpoint UUID)
	srv.RefreshNetwork("wlan0=192.168.55.10/24")
	srv.RefreshNetwork("wlan0=192.168.55.20/24")

	if !srv.IsRunning() {
		t.Fatal("expected SMB server to stay running after RefreshNetwork")
	}
	if srv.discovery.wsd.endpointUUID != uuidBefore {
		t.Fatalf("WSD endpointUUID changed across RefreshNetwork: before=%q after=%q", uuidBefore, srv.discovery.wsd.endpointUUID)
	}

	// Self-IP multicast filter check: non-loopback local LAN IPs are blocked while 127.0.0.1 stays allowed
	lanSelf := net.IPv4(192, 168, 55, 20)
	if !(!lanSelf.IsLoopback() && isLocalIP(lanSelf)) {
		t.Fatalf("expected self-IP guard to match injected LAN IP %s", lanSelf)
	}
	loopback := net.IPv4(127, 0, 0, 1)
	if !loopback.IsLoopback() && isLocalIP(loopback) {
		t.Fatalf("loopback IP must remain allowed for local loopback discovery tests")
	}

	// Verify SMB file share still serves files without interruption after RefreshNetwork
	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	d := &cloudsoda.Dialer{
		Initiator: &cloudsoda.NTLMInitiator{
			User:     "admin",
			Password: "secret123",
		},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	s, err := d.Dial(ctx, addr)
	if err != nil {
		t.Fatalf("cloudsoda Dial after RefreshNetwork failed: %v", err)
	}
	defer s.Logoff()

	share, err := s.Mount("share")
	if err != nil {
		t.Fatalf("Mount failed: %v", err)
	}
	defer share.Umount()

	data, err := share.ReadFile("roam.txt")
	if err != nil || string(data) != "roam-ok" {
		t.Fatalf("read after RefreshNetwork mismatch: data=%q err=%v", string(data), err)
	}
}

func TestGuestAndAnonymousLogon(t *testing.T) {
	tempDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(tempDir, "guest.txt"), []byte("guest-ok"), 0644); err != nil {
		t.Fatal(err)
	}

	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "", "", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	for _, creds := range []struct {
		name string
		user string
		pass string
	}{
		{"anonymous", "", ""},
		{"windows-local-user-guest-fallback", "WindowsUser", "random"},
	} {
		t.Run(creds.name, func(t *testing.T) {
			d := &cloudsoda.Dialer{
				Initiator: &cloudsoda.NTLMInitiator{
					User:     creds.user,
					Password: creds.pass,
				},
			}
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			s, err := d.Dial(ctx, addr)
			if err != nil {
				t.Fatalf("guest dial (%s) failed: %v", creds.name, err)
			}
			defer s.Logoff()

			share, err := s.Mount("share")
			if err != nil {
				t.Fatalf("guest mount failed: %v", err)
			}
			defer share.Umount()

			data, err := share.ReadFile("guest.txt")
			if err != nil || string(data) != "guest-ok" {
				t.Fatalf("guest read mismatch: data=%q err=%v", string(data), err)
			}
		})
	}
}

func TestConcurrentSMBMountAndDeepTraversal(t *testing.T) {
	tempDir := t.TempDir()
	// Create nested tree including a subfolder literally named "share"
	deepDir := filepath.Join(tempDir, "share", "nested", "level2")
	if err := os.MkdirAll(deepDir, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(deepDir, "data.bin"), []byte("concurrent-smb-payload"), 0644); err != nil {
		t.Fatal(err)
	}

	srv := NewServer()
	srv.SetDiscoveryEnabled(false)
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "secret123", false); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Stop()

	addr := net.JoinHostPort("127.0.0.1", itoaPort(srv.GetPort()))
	var wg sync.WaitGroup
	errs := make(chan error, 16)

	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func(worker int) {
			defer wg.Done()
			d := &cloudsoda.Dialer{
				Initiator: &cloudsoda.NTLMInitiator{
					User:     "admin",
					Password: "secret123",
				},
			}
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			s, err := d.Dial(ctx, addr)
			if err != nil {
				errs <- fmt.Errorf("worker %d dial: %w", worker, err)
				return
			}
			defer s.Logoff()

			sh, err := s.Mount("share")
			if err != nil {
				errs <- fmt.Errorf("worker %d mount: %w", worker, err)
				return
			}
			defer sh.Umount()

			if _, err := sh.ReadDir("."); err != nil {
				errs <- fmt.Errorf("worker %d readdir root: %w", worker, err)
				return
			}
			if _, err := sh.ReadDir(filepath.Join("share", "nested", "level2")); err != nil {
				errs <- fmt.Errorf("worker %d readdir nested: %w", worker, err)
				return
			}
			data, err := sh.ReadFile(filepath.Join("share", "nested", "level2", "data.bin"))
			if err != nil || string(data) != "concurrent-smb-payload" {
				errs <- fmt.Errorf("worker %d readfile: data=%q err=%v", worker, string(data), err)
				return
			}
			tmpOut := fmt.Sprintf("worker_%d.txt", worker)
			if err := sh.WriteFile(tmpOut, []byte("ok"), 0644); err != nil {
				errs <- fmt.Errorf("worker %d write: %w", worker, err)
				return
			}
		}(i)
	}
	wg.Wait()
	close(errs)
	for e := range errs {
		t.Error(e)
	}
}

func itoaPort(p int) string {
	if p == 0 {
		return "0"
	}
	var b [16]byte
	i := len(b)
	for p > 0 {
		i--
		b[i] = byte('0' + p%10)
		p /= 10
	}
	return string(b[i:])
}
