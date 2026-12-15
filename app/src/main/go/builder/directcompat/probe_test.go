package directcompat

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"math/big"
	"net"
	"testing"
	"time"

	quic "github.com/apernet/quic-go"
)

func testServer(t *testing.T) (*net.UDPAddr, *x509.CertPool) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	template := &x509.Certificate{SerialNumber: big.NewInt(1), DNSNames: []string{"localhost"},
		NotBefore: time.Now().Add(-time.Minute), NotAfter: time.Now().Add(time.Hour),
		KeyUsage:    x509.KeyUsageDigitalSignature | x509.KeyUsageCertSign,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, IsCA: true, BasicConstraintsValid: true}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	certificate, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(certificate)
	listener, err := quic.ListenAddr("127.0.0.1:0", &tls.Config{
		Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}, NextProtos: []string{"h3"},
	}, nil)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(func() { cancel(); listener.Close() })
	go func() {
		for {
			connection, acceptErr := listener.Accept(ctx)
			if acceptErr != nil {
				return
			}
			go func() { <-ctx.Done(); connection.CloseWithError(0, "test_complete") }()
		}
	}()
	return listener.Addr().(*net.UDPAddr), roots
}

func TestVerifiedHandshake(t *testing.T) {
	address, roots := testServer(t)
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if err := handshake(ctx, address, &tls.Config{RootCAs: roots, ServerName: "localhost", MinVersion: tls.VersionTLS13, NextProtos: []string{"h3"}}); err != nil {
		t.Fatal(err)
	}
}

func TestUntrustedCertificateRejected(t *testing.T) {
	address, _ := testServer(t)
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if err := handshake(ctx, address, &tls.Config{RootCAs: x509.NewCertPool(), ServerName: "localhost", NextProtos: []string{"h3"}}); err == nil {
		t.Fatal("untrusted certificate accepted")
	}
}

func TestWrongHostnameRejected(t *testing.T) {
	address, roots := testServer(t)
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if err := handshake(ctx, address, &tls.Config{RootCAs: roots, ServerName: "wrong.example", NextProtos: []string{"h3"}}); err == nil {
		t.Fatal("wrong certificate hostname accepted")
	}
}

func TestUnavailableUDPRespectsDeadline(t *testing.T) {
	packet, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer packet.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 80*time.Millisecond)
	defer cancel()
	start := time.Now()
	if err := handshake(ctx, packet.LocalAddr().(*net.UDPAddr), &tls.Config{ServerName: "localhost", NextProtos: []string{"h3"}}); err == nil {
		t.Fatal("silent UDP endpoint accepted")
	}
	if time.Since(start) > time.Second {
		t.Fatal("probe exceeded caller deadline")
	}
}

func TestInvalidOriginsDoNotReachDNS(t *testing.T) {
	for _, origin := range []string{"http://example.com", "https://user:pass@example.com", "https://example.com:8443", "https://example.com/path", "https://example.com?q=1"} {
		if result := probeOrigin(context.Background(), origin); result.OK || result.Reason != "invalid_origin" {
			t.Fatalf("invalid origin accepted: %s", origin)
		}
	}
}
