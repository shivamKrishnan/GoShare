package ntlm

import (
	"bytes"
	"crypto/hmac"
	"crypto/md5"
	"crypto/rand"
	"crypto/rc4"
	"errors"
	"strings"
	"time"

	"github.com/macos-fuse-t/go-smb2/internal/smb2"
	"github.com/macos-fuse-t/go-smb2/internal/utf16le"
)

// NTLM v2 server
type Server struct {
	targetName string
	nbName     string
	nbDomain   string
	dnsDomain  string
	dnsName    string
	accounts   map[string]string // User: Password
	allowGuest bool

	nmsg    []byte
	cmsg    []byte
	session *Session
}

func NewServer(targetName, nbName, nbDomain, dnsName, dnsDomain string) *Server {
	return &Server{
		targetName: targetName,
		nbName:     nbName,
		nbDomain:   nbDomain,
		dnsDomain:  dnsDomain,
		dnsName:    dnsName,
		accounts:   make(map[string]string),
	}
}

func (s *Server) AddAccount(user, password string) {
	s.accounts[user] = password
}

func (s *Server) AllowGuest() {
	s.allowGuest = true
}

func (s *Server) lookupPassword(user string) (string, bool) {
	if pw, ok := s.accounts[user]; ok {
		return pw, true
	}
	for k, v := range s.accounts {
		if strings.EqualFold(k, user) {
			return v, true
		}
	}
	return "", false
}

func (s *Server) Challenge(nmsg []byte) (cmsg []byte, err error) {
	//        NegotiateMessage
	//   0-8: Signature
	//  8-12: MessageType
	// 12-16: NegotiateFlags
	// 16-24: DomainNameFields
	// 24-32: WorkstationFields
	// 32-40: Version
	//   40-: Payload

	if len(nmsg) < 32 {
		return nil, errors.New("message length is too short")
	}

	if !bytes.Equal(nmsg[:8], signature) {
		return nil, errors.New("invalid signature")
	}

	if le.Uint32(nmsg[8:12]) != NtLmNegotiate {
		return nil, errors.New("invalid message type")
	}

	s.nmsg = append([]byte(nil), nmsg...)

	clientFlags := le.Uint32(nmsg[12:16])
	flags := clientFlags & defaultFlags
	flags |= NTLMSSP_NEGOTIATE_TARGET_INFO

	challTargetNameStr := s.targetName
	isDomainTarget := false
	if challTargetNameStr == "" {
		if s.nbName != "" {
			challTargetNameStr = s.nbName
		} else if s.nbDomain != "" {
			challTargetNameStr = s.nbDomain
			isDomainTarget = true
		} else {
			challTargetNameStr = "GOSHARE-SMB"
		}
	}

	if flags&NTLMSSP_REQUEST_TARGET != 0 {
		flags &^= NTLMSSP_TARGET_TYPE_DOMAIN | NTLMSSP_TARGET_TYPE_SERVER
		if isDomainTarget {
			flags |= NTLMSSP_TARGET_TYPE_DOMAIN
		} else {
			flags |= NTLMSSP_TARGET_TYPE_SERVER
		}
	}

	var ti TargetInfo
	if len(s.nbDomain) > 0 {
		ti = append(ti, AvPair{MsvAvNbDomainName, utf16le.EncodeStringToBytes(s.nbDomain)})
	}
	if len(s.nbName) > 0 {
		ti = append(ti, AvPair{MsvAvNbComputerName, utf16le.EncodeStringToBytes(s.nbName)})
	}
	if len(s.dnsDomain) > 0 {
		ti = append(ti, AvPair{MsvAvDnsDomainName, utf16le.EncodeStringToBytes(s.dnsDomain)})
	}
	if len(s.dnsName) > 0 {
		ti = append(ti, AvPair{MsvAvDnsComputerName, utf16le.EncodeStringToBytes(s.dnsName)})
	}
	b := [8]byte{}
	t := smb2.NsecToFiletime(time.Now().UnixNano())
	t.Encode(b[:])
	ti = append(ti, AvPair{MsvAvTimestamp, b[:]})
	ti = append(ti, AvPair{MsvAvEOL, nil})

	//        ChallengeMessage
	//   0-8: Signature
	//  8-12: MessageType
	// 12-20: TargetNameFields
	// 20-24: NegotiateFlags
	// 24-32: ServerChallenge
	// 32-40: _
	// 40-48: TargetInfoFields
	// 48-56: Version (optional, present if NTLMSSP_NEGOTIATE_VERSION)
	//   56-: Payload (TargetName followed by TargetInfo)

	headerSize := 48
	if flags&NTLMSSP_NEGOTIATE_VERSION != 0 {
		headerSize = 56
	}

	var targetName []byte
	if flags&NTLMSSP_REQUEST_TARGET != 0 {
		if flags&NTLMSSP_NEGOTIATE_UNICODE != 0 {
			targetName = utf16le.EncodeStringToBytes(challTargetNameStr)
		} else {
			targetName = []byte(challTargetNameStr)
		}
	}

	var tiSize int
	if flags&NTLMSSP_NEGOTIATE_TARGET_INFO != 0 {
		tiSize = ti.Size()
	}

	cmsg = make([]byte, headerSize+len(targetName)+tiSize)

	copy(cmsg[:8], signature)
	le.PutUint32(cmsg[8:12], NtLmChallenge)
	le.PutUint32(cmsg[20:24], flags)

	if _, err = rand.Read(cmsg[24:32]); err != nil {
		return nil, err
	}

	if flags&NTLMSSP_NEGOTIATE_VERSION != 0 {
		copy(cmsg[48:56], version)
	}

	off := headerSize
	if len(targetName) > 0 {
		n := copy(cmsg[off:], targetName)
		le.PutUint16(cmsg[12:14], uint16(n))
		le.PutUint16(cmsg[14:16], uint16(n))
		le.PutUint32(cmsg[16:20], uint32(off))
		off += n
	}

	if flags&NTLMSSP_NEGOTIATE_TARGET_INFO != 0 {
		ti.Encode(cmsg[off:])
		n := ti.Size()
		le.PutUint16(cmsg[40:42], uint16(n))
		le.PutUint16(cmsg[42:44], uint16(n))
		le.PutUint32(cmsg[44:48], uint32(off))
		off += n
	}

	s.cmsg = cmsg

	return cmsg, nil
}

func extractSecBuf(msg []byte, fieldsOff int, errMsg string) ([]byte, error) {
	l := uint64(le.Uint16(msg[fieldsOff : fieldsOff+2]))
	maxLen := uint64(le.Uint16(msg[fieldsOff+2 : fieldsOff+4]))
	if maxLen < l {
		return nil, errors.New(errMsg)
	}
	if l == 0 {
		return nil, nil
	}
	off := uint64(le.Uint32(msg[fieldsOff+4 : fieldsOff+8]))
	if off+l > uint64(len(msg)) {
		return nil, errors.New(errMsg)
	}
	return msg[off : off+l], nil
}

func (s *Server) Authenticate(amsg []byte) (err error) {
	//        AuthenticateMessage
	//   0-8: Signature
	//  8-12: MessageType
	// 12-20: LmChallengeResponseFields
	// 20-28: NtChallengeResponseFields
	// 28-36: DomainNameFields
	// 36-44: UserNameFields
	// 44-52: WorkstationFields
	// 52-60: EncryptedRandomSessionKeyFields
	// 60-64: NegotiateFlags
	// 64-72: Version
	// 72-88: MIC
	//   88-: Payload

	if len(s.cmsg) < 32 {
		return errors.New("missing challenge state")
	}

	if len(amsg) < 64 {
		return errors.New("message length is too short")
	}

	if !bytes.Equal(amsg[:8], signature) {
		return errors.New("invalid signature")
	}

	if le.Uint32(amsg[8:12]) != NtLmAuthenticate {
		return errors.New("invalid message type")
	}

	flags := le.Uint32(amsg[60:64])

	ntChallengeResponse, err := extractSecBuf(amsg, 20, "invalid NT challenge format")
	if err != nil {
		return err
	}
	domainName, err := extractSecBuf(amsg, 28, "invalid domain name format")
	if err != nil {
		return err
	}
	userName, err := extractSecBuf(amsg, 36, "invalid user name format")
	if err != nil {
		return err
	}
	encryptedRandomSessionKey, err := extractSecBuf(amsg, 52, "invalid session key format")
	if err != nil {
		return err
	}

	if len(userName) == 0 && len(ntChallengeResponse) == 0 {
		if !s.allowGuest {
			return errors.New("credential is empty")
		}
		s.session = &Session{
			isClientSide:       false,
			isGuest:            true,
			user:               "guest",
			negotiateFlags:     flags,
			exportedSessionKey: make([]byte, 16),
		}
		return nil
	}

	user := utf16le.DecodeToString(userName)
	acctPassword, accountFound := s.lookupPassword(user)
	if !accountFound && !s.allowGuest {
		return errors.New("no such user " + user)
	}

	// In pure guest/no-auth mode (AllowGuest=true with no configured accounts),
	// Windows Explorer automatically attempts the currently signed-in local Windows
	// user first; accept as a guest session cleanly unless explicit accounts exist.
	if !accountFound && s.allowGuest && len(s.accounts) == 0 {
		s.session = &Session{
			isClientSide:       false,
			isGuest:            true,
			user:               user,
			negotiateFlags:     flags,
			exportedSessionKey: make([]byte, 16),
		}
		return nil
	}

	if len(ntChallengeResponse) < 44 {
		return errors.New("invalid NT challenge response length")
	}

	expectedNtChallengeResponse := make([]byte, len(ntChallengeResponse))
	ntlmv2ClientChallenge := ntChallengeResponse[16:]
	USER := utf16le.EncodeStringToBytes(strings.ToUpper(user))
	password := utf16le.EncodeStringToBytes(acctPassword)
	h := hmac.New(md5.New, ntowfv2(USER, password, domainName))
	serverChallenge := s.cmsg[24:32]
	timeStamp := ntlmv2ClientChallenge[8:16]
	clientChallenge := ntlmv2ClientChallenge[16:24]
	targetInfo := ntlmv2ClientChallenge[28:]
	encodeNtlmv2Response(expectedNtChallengeResponse, h, serverChallenge, clientChallenge, timeStamp, bytesEncoder(targetInfo))
	if !bytes.Equal(ntChallengeResponse, expectedNtChallengeResponse) {
		return errors.New("login failure")
	}

	session := new(Session)
	session.isClientSide = false
	session.isGuest = !accountFound
	session.user = user
	session.negotiateFlags = flags

	h.Reset()
	h.Write(ntChallengeResponse[:16])
	sessionBaseKey := h.Sum(nil)

	keyExchangeKey := sessionBaseKey // if ntlm version == 2

	if flags&NTLMSSP_NEGOTIATE_KEY_EXCH != 0 && len(encryptedRandomSessionKey) > 0 {
		session.exportedSessionKey = make([]byte, len(encryptedRandomSessionKey))
		cipher, err := rc4.NewCipher(keyExchangeKey)
		if err != nil {
			return err
		}
		cipher.XORKeyStream(session.exportedSessionKey, encryptedRandomSessionKey)
	} else {
		session.exportedSessionKey = keyExchangeKey
	}

	if infoMap, ok := parseAvPairs(targetInfo); ok {
		if avFlags, ok := infoMap[MsvAvFlags]; ok && len(avFlags) >= 4 && le.Uint32(avFlags)&0x02 != 0 {
			micOff := 64
			if flags&NTLMSSP_NEGOTIATE_VERSION != 0 {
				micOff = 72
			}
			if len(amsg) < micOff+16 {
				return errors.New("invalid authenticate MIC length")
			}
			MIC := make([]byte, 16)
			amsgCopy := append([]byte(nil), amsg...)
			copy(MIC, amsgCopy[micOff:micOff+16])
			copy(amsgCopy[micOff:micOff+16], zero[:])

			h = hmac.New(md5.New, session.exportedSessionKey)
			h.Write(s.nmsg)
			h.Write(s.cmsg)
			h.Write(amsgCopy)
			if !bytes.Equal(MIC, h.Sum(nil)) {
				return errors.New("login failure")
			}
		}
	}

	if len(session.exportedSessionKey) > 0 {
		session.clientSigningKey = signKey(flags, session.exportedSessionKey, true)
		session.serverSigningKey = signKey(flags, session.exportedSessionKey, false)

		if len(session.exportedSessionKey) >= 5 {
			session.clientHandle, err = rc4.NewCipher(sealKey(flags, session.exportedSessionKey, true))
			if err != nil {
				return err
			}

			session.serverHandle, err = rc4.NewCipher(sealKey(flags, session.exportedSessionKey, false))
			if err != nil {
				return err
			}
		}
	}

	s.session = session

	return nil
}

func (s *Server) Session() *Session {
	return s.session
}
