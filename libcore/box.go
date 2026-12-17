package libcore

import (
	"context"
	"errors"
	"fmt"
	"io"
	"libcore/device"
	"log"
	"os"
	"runtime"
	"runtime/debug"
	"strings"
	"sync"

	"github.com/matsuridayo/libneko/speedtest"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/boxapi"
	"github.com/sagernet/sing-box/protocol/group"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/route"
	"github.com/sagernet/sing/service"
	"github.com/sagernet/sing/service/pause"
)

func init() {
	dialer.DoNotSelectInterface = true
}

// Fail at compile time if the pinned core drops the recovery ownership API.
type coordinatedAndroidRecovery interface {
	TryCoordinatedAndroidRefresh(context.Context) (bool, error)
}

var _ coordinatedAndroidRecovery = (*route.NetworkManager)(nil)

var mainInstance *BoxInstance

func VersionBox() string {
	version := []string{
		"NF Core: " + constant.Version,
		runtime.Version() + "@" + runtime.GOOS + "/" + runtime.GOARCH,
	}

	var tags string
	debugInfo, loaded := debug.ReadBuildInfo()
	if loaded {
		for _, setting := range debugInfo.Settings {
			switch setting.Key {
			case "-tags":
				tags = setting.Value
			}
		}
	}

	if tags != "" {
		version = append(version, tags)
	}

	return strings.Join(version, "\n")
}

func ResetAllConnections(system bool) {
	if system {
		// conntrack was removed from sing-box 1.14; drop every tracked
		// connection by resetting the network of the running instance.
		if mainInstance != nil && mainInstance.Box != nil {
			mainInstance.Box.Router().ResetNetwork()
		}
		log.Println("Reset system connections done")
	} else {
		log.Println("TODO: Reset user connections")
	}
}

type BoxInstance struct {
	access sync.Mutex

	*box.Box
	cancel context.CancelFunc
	ctx context.Context
	networkRefreshCancel context.CancelFunc
	state  int
	managedDNSCacheLease *os.File
	protectStartErr error

	v2api        *boxapi.SbV2rayServer
	selector     *group.Selector
	pauseManager pause.Manager
}

func NewSingBoxInstance(config string, localTransport LocalDNSTransport) (b *BoxInstance, err error) {
	defer device.DeferPanicToError("NewSingBoxInstance", func(err_ error) { err = err_ })

	// create box context
	ctx, cancel := context.WithCancel(context.Background())
	ctx = hubAndroidContext(ctx, localTransport)
	ctx = service.ContextWithDefaultRegistry(ctx)
	service.MustRegister[adapter.PlatformInterface](ctx, boxPlatformInterfaceInstance)

	// parse options
	var options option.Options
	err = options.UnmarshalJSONContext(ctx, []byte(config))
	if err != nil {
		return nil, fmt.Errorf("decode config: %v", err)
	}

	// create box
	instance, err := box.New(box.Options{
		Options:           options,
		Context:           ctx,
		PlatformLogWriter: boxPlatformLogWriter,
	})
	if err != nil {
		cancel()
		return nil, fmt.Errorf("create service: %v", err)
	}

	b = &BoxInstance{
		Box:          instance,
		cancel:       cancel,
		ctx:          ctx,
		pauseManager: service.FromContext[pause.Manager](ctx),
	}

	// selector
	if proxy, ok := b.Outbound().Outbound("proxy"); ok {
		if selector, ok := proxy.(*group.Selector); ok {
			b.selector = selector
		}
	}

	return b, nil
}

func (b *BoxInstance) Start() (err error) {
	b.access.Lock()
	defer b.access.Unlock()

	defer device.DeferPanicToError("box.Start", func(err_ error) { err = err_ })

	if b.state == 0 {
		if b.protectStartErr != nil { return b.protectStartErr }
		b.state = 1
		return b.Box.Start()
	}
	return errors.New("already started")
}

func (b *BoxInstance) Close() (err error) {
	b.access.Lock()
	defer b.access.Unlock()

	defer device.DeferPanicToError("box.Close", func(err_ error) { err = err_ })

	// no double close
	if b.state == 2 {
		return nil
	}
	b.state = 2
	if b.networkRefreshCancel != nil {
		b.networkRefreshCancel()
		b.networkRefreshCancel = nil
	}
	if b.managedDNSCacheLease != nil {
		// Retain the lease until Box.Close returns. The preflight also checks
		// the DB's own flock if the native close did not release it.
		defer b.managedDNSCacheLease.Close()
		b.managedDNSCacheLease = nil
	}

	// clear main instance
	if mainInstance == b {
		mainInstance = nil
		defer func() {
			if mainInstance == nil { _ = goServeProtect(false) }
		}()
	}

	// close box
	if b.cancel != nil {
		b.cancel()
	}
	if b.Box != nil {
		b.Box.Close()
	}

	return nil
}

// RefreshNetwork closes tracked flows and notifies endpoint/outbound interface
// listeners without tearing down the box, Android TUN or DNS cache lease.
// Network reset alone only resets DNS transports; cached answers can survive a handover.
func (b *BoxInstance) RefreshNetwork() error {
	return b.refreshNetwork(nil)
}

// RefreshNetworkForAndroid uses the physical network reported by VpnService,
// not the embedded core's interface monitor stub.
func (b *BoxInstance) RefreshNetworkForAndroid(networkID string, interfaceName string, physicalChanged bool) error {
	return b.refreshNetwork(&adapter.AndroidNetworkRefresh{NetworkID: networkID, InterfaceName: interfaceName, PhysicalChanged: physicalChanged})
}

func (b *BoxInstance) refreshNetwork(refresh *adapter.AndroidNetworkRefresh) (err error) {
	b.access.Lock()
	defer b.access.Unlock()
	defer device.DeferPanicToError("box.RefreshNetwork", func(err_ error) { err = err_ })
	if b.state != 1 || b.Box == nil || b.ctx == nil || b.ctx.Err() != nil {
		return errors.New("box is not running")
	}
	if b.networkRefreshCancel != nil {
		b.networkRefreshCancel()
	}
	ctx, cancel := context.WithCancel(b.ctx)
	b.networkRefreshCancel = cancel
	if refresh != nil {
		ctx = adapter.WithAndroidNetworkRefresh(ctx, *refresh)
	}
	network := b.Box.Network()
	physical := refresh != nil && refresh.PhysicalChanged
	return runAndroidNetworkRefresh(ctx, physical,
		func(ctx context.Context) (bool, error) {
			coordinator, ok := network.(coordinatedAndroidRecovery)
			if !ok {
				return false, errors.New("core network recovery ownership API unavailable")
			}
			return coordinator.TryCoordinatedAndroidRefresh(ctx)
		},
		network.ResetNetwork,
		func() {
			if router := service.FromContext[adapter.DNSRouter](b.ctx); router != nil {
				router.ClearCache()
			}
		},
		func(ctx context.Context) error {
			if refresh == nil {
				return nil
			}
			for _, endpoint := range b.Box.Endpoint().Endpoints() {
				if listener, ok := endpoint.(interface{ RefreshAndroidNetwork(context.Context) error }); ok {
					if err := listener.RefreshAndroidNetwork(ctx); err != nil {
						return err
					}
				}
			}
			return nil
		},
	)
}

// NotifyUnderlayRestored is a narrow recovery hint, not a network reset.
// Healthy endpoints, other protocols and existing connections are untouched.
func (b *BoxInstance) NotifyUnderlayRestored() {
	b.access.Lock()
	defer b.access.Unlock()
	if b.state != 1 || b.Box == nil || b.ctx == nil || b.ctx.Err() != nil {
		return
	}
	for _, endpoint := range b.Box.Endpoint().Endpoints() {
		if listener, ok := endpoint.(interface{ NotifyAndroidUnderlayRestored() }); ok {
			listener.NotifyAndroidUnderlayRestored()
		}
	}
}

func (b *BoxInstance) Sleep() {
	if b.pauseManager != nil {
		b.pauseManager.DevicePause()
	}
	// _ = b.Box.Router().ResetNetwork()
}

func (b *BoxInstance) Wake() {
	if b.pauseManager != nil {
		b.pauseManager.DeviceWake()
	}
}

func (b *BoxInstance) SetAsMain() {
	mainInstance = b
	b.protectStartErr = goServeProtect(true)
}

func (b *BoxInstance) SetV2rayStats(outbounds string) {
	b.access.Lock()
	defer b.access.Unlock()
	if b.v2api != nil {
		log.Println("duplicate call of SetV2rayStats")
		return
	}
	b.v2api = boxapi.NewSbV2rayServer(option.V2RayStatsServiceOptions{
		Enabled:   true,
		Outbounds: strings.Split(outbounds, "\n"),
	})
	b.Box.Router().AppendTracker(b.v2api.StatsService())
}

func (b *BoxInstance) QueryStats(tag, direct string) int64 {
	if b.v2api == nil {
		return 0
	}
	return b.v2api.QueryStats(fmt.Sprintf("outbound>>>%s>>>traffic>>>%s", tag, direct))
}

func (b *BoxInstance) SelectOutbound(tag string) bool {
	b.access.Lock()
	defer b.access.Unlock()
	if b.state != 1 || b.Box == nil || b.ctx == nil || b.ctx.Err() != nil || b.selector == nil {
		return false
	}
	// Remote DNS follows the selector, but the DNS answer cache belongs to
	// the box, not to its individual member. Do not reuse the previous
	// member's cached answers after the application changes the selection.
	// Keep the TUN, existing selector interruption policy and FakeIP store.
	return selectOutboundAndInvalidateDNS(tag, b.selector.SelectOutbound, func() {
		if router := service.FromContext[adapter.DNSRouter](b.ctx); router != nil {
			router.ClearCache()
		}
	})
}

func UrlTest(i *BoxInstance, link string, timeout int32) (latency int32, err error) {
	defer device.DeferPanicToError("box.UrlTest", func(err_ error) { err = err_ })
	var connectionTracker adapter.ConnectionTracker
	// test i
	if i != nil {
		if i.v2api != nil {
			connectionTracker = i.v2api.StatsService()
		}
		return speedtest.UrlTest(boxapi.CreateProxyHttpClient(i.Box, connectionTracker), link, timeout, speedtest.UrlTestStandard_RTT)
	}
	// test direct
	if mainInstance == nil {
		return speedtest.UrlTest(boxapi.CreateProxyHttpClient(nil, nil), link, timeout, speedtest.UrlTestStandard_RTT)
	}
	// test mainInstance
	if mainInstance.v2api != nil {
		connectionTracker = mainInstance.v2api.StatsService()
	}
	return speedtest.UrlTest(boxapi.CreateProxyHttpClient(mainInstance.Box, connectionTracker), link, timeout, speedtest.UrlTestStandard_RTT)
}

var protectCloser io.Closer

func goServeProtect(start bool) error {
	if protectCloser != nil {
		_ = protectCloser.Close()
		protectCloser = nil
	}
	if !start { return nil }
	listener, err := startSocketProtectServer("protect_path", func(fd int) error {
		return intfBox.AutoDetectInterfaceControl(int32(fd))
	})
	if err != nil { return fmt.Errorf("start socket protect IPC: %w", err) }
	protectCloser = listener
	return nil
}
