package configcheck

import (
	"encoding/json"
	"os"
	"strings"
	"testing"

	"github.com/xtls/xray-core/app/proxyman"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/transport/internet"
)

// Consume Kotlin's real builder output, not a second hand-written configuration.
// Build/inspect only: no listener, DNS query, credentials, APK or device operation.
func TestRuntimeSecureDNSConfigurationUsesNativeResolver(t *testing.T) {
	fixture := os.Getenv("CUNYING_DNS_FIXTURE")
	if fixture == "" {
		t.Skip("run JVM SecureDnsConfigTest first and set CUNYING_DNS_FIXTURE")
	}
	data, err := os.ReadFile(fixture)
	if err != nil {
		t.Fatal(err)
	}
	var cfg conf.Config
	if err = json.Unmarshal(data, &cfg); err != nil {
		t.Fatal(err)
	}
	built, err := cfg.Build()
	if err != nil {
		t.Fatal(err)
	}
	senderMessage, err := built.Outbound[0].SenderSettings.GetInstance()
	if err != nil {
		t.Fatal(err)
	}
	sender := senderMessage.(*proxyman.SenderConfig)
	if sender.StreamSettings == nil || sender.StreamSettings.SocketSettings == nil ||
		sender.StreamSettings.SocketSettings.DomainStrategy != internet.DomainStrategy_USE_IP {
		t.Fatal("DNS servers configured but direct target lookup does not use Xray DNS")
	}
	dns, err := cfg.DNSConfig.Build()
	if err != nil {
		t.Fatal(err)
	}
	address := dns.NameServer[0].Address.Address.GetDomain()
	if !strings.HasPrefix(address, "https+local://") {
		t.Fatalf("DNS endpoint bootstrap must avoid recursive direct lookup: %s", address)
	}
}
