package smb2

import (
	"encoding/asn1"

	"github.com/macos-fuse-t/go-smb2/internal/ntlm"
	"github.com/macos-fuse-t/go-smb2/internal/spnego"
)

type Authenticator interface {
	oid() asn1.ObjectIdentifier
	challenge(sc []byte) ([]byte, error)
	authenticate(sc []byte) (string, error)
	sum(bs []byte) []byte // GSS_getMIC
	sessionKey() []byte   // QueryContextAttributes(ctx, SECPKG_ATTR_SESSION_KEY, &out)
}

type cloner interface {
	clone() Authenticator
}

type guestChecker interface {
	isGuest() bool
}

// NTLMAuthenticator implements session-setup through NTLMv2.
// It doesn't support NTLMv1. You can use Hash instead of Password.
type NTLMAuthenticator struct {
	UserPassword map[string]string
	TargetSPN    string
	NbDomain     string
	NbName       string
	DnsName      string
	DnsDomain    string
	AllowGuest   bool

	ntlm   *ntlm.Server
	seqNum uint32
}

func (i *NTLMAuthenticator) clone() Authenticator {
	if i == nil {
		return nil
	}
	up := make(map[string]string, len(i.UserPassword))
	for u, p := range i.UserPassword {
		up[u] = p
	}
	return &NTLMAuthenticator{
		UserPassword: up,
		TargetSPN:    i.TargetSPN,
		NbDomain:     i.NbDomain,
		NbName:       i.NbName,
		DnsName:      i.DnsName,
		DnsDomain:    i.DnsDomain,
		AllowGuest:   i.AllowGuest,
	}
}

func (i *NTLMAuthenticator) isGuest() bool {
	if i.ntlm == nil {
		return false
	}
	return i.ntlm.Session().IsGuest()
}

func (i *NTLMAuthenticator) oid() asn1.ObjectIdentifier {
	return spnego.NlmpOid
}

func (i *NTLMAuthenticator) challenge(sc []byte) ([]byte, error) {
	i.ntlm = ntlm.NewServer(i.TargetSPN, i.NbName, i.NbDomain, i.DnsName, i.DnsDomain)
	for u, p := range i.UserPassword {
		i.ntlm.AddAccount(u, p)
	}
	if i.AllowGuest {
		i.ntlm.AllowGuest()
	}

	nmsg, err := i.ntlm.Challenge(sc)
	if err != nil {
		return nil, err
	}
	return nmsg, nil
}

func (i *NTLMAuthenticator) authenticate(sc []byte) (string, error) {
	if i.ntlm == nil {
		return "", nil
	}
	err := i.ntlm.Authenticate(sc)
	if err == nil {
		return i.ntlm.Session().User(), nil
	}
	return "", err
}

func (i *NTLMAuthenticator) sum(bs []byte) []byte {
	if i.ntlm == nil {
		return nil
	}
	mic, _ := i.ntlm.Session().Sum(bs, i.seqNum)
	return mic
}

func (i *NTLMAuthenticator) sessionKey() []byte {
	if i.ntlm == nil {
		return nil
	}
	return i.ntlm.Session().SessionKey()
}

func (i *NTLMAuthenticator) infoMap() *ntlm.InfoMap {
	if i.ntlm == nil {
		return &ntlm.InfoMap{}
	}
	return i.ntlm.Session().InfoMap()
}
