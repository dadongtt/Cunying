// Package directcompat checks QUIC reachability without fetching a page or
// intercepting the browser's TLS connection.
package directcompat

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"net"
	"net/url"
	"time"

	quic "github.com/apernet/quic-go"
)

const ProbeTimeout = 2 * time.Second

type Result struct {
	OK        bool   `json:"ok"`
	Reason    string `json:"reason"`
	ElapsedMs int64  `json:"elapsedMs"`
}

func ProbeJSON(origin string) string {
	start := time.Now()
	ctx, cancel := context.WithTimeout(context.Background(), ProbeTimeout)
	defer cancel()
	result := probeOrigin(ctx, origin)
	result.ElapsedMs = time.Since(start).Milliseconds()
	data, _ := json.Marshal(result)
	return string(data)
}

func probeOrigin(ctx context.Context, origin string) Result {
	u, err := url.Parse(origin)
	if err != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil ||
		(u.Port() != "" && u.Port() != "443") || u.RawQuery != "" || u.Fragment != "" ||
		(u.Path != "" && u.Path != "/") {
		return Result{Reason: "invalid_origin"}
	}
	ips, err := net.DefaultResolver.LookupIPAddr(ctx, u.Hostname())
	if err != nil || len(ips) == 0 {
		return Result{Reason: "dns_failed"}
	}
	address := &net.UDPAddr{IP: ips[0].IP, Zone: ips[0].Zone, Port: 443}
	config := &tls.Config{ServerName: u.Hostname(), MinVersion: tls.VersionTLS13, NextProtos: []string{"h3"}}
	if err := handshake(ctx, address, config); err != nil {
		return Result{Reason: "quic_unavailable"}
	}
	return Result{OK: true, Reason: "verified_h3"}
}

func handshake(ctx context.Context, address *net.UDPAddr, config *tls.Config) error {
	network := "udp6"
	if address.IP.To4() != nil {
		network = "udp4"
	}
	packet, err := net.ListenUDP(network, &net.UDPAddr{})
	if err != nil {
		return err
	}
	defer packet.Close()
	transport := &quic.Transport{Conn: packet}
	defer transport.Close()
	connection, err := transport.Dial(ctx, address, config, &quic.Config{
		HandshakeIdleTimeout: 1200 * time.Millisecond,
		MaxIdleTimeout:       ProbeTimeout,
	})
	if err != nil {
		return err
	}
	defer connection.CloseWithError(0, "compatibility_check_complete")
	return nil
}
