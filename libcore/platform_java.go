package libcore

var intfBox BoxPlatformInterface
var intfHub HubPlatformInterface

var isBgProcess bool

type HubPlatformInterface interface {
	UseOfficialAssets() bool
	Selector_OnProxySelected(selectorTag string, tag string)
}

type BoxPlatformInterface interface {
	AutoDetectInterfaceControl(fd int32) error
	BindAndroidWireGuardSocket(fd int32) error
	BindHandshakeDetourSocket(fd int32, expected int64) (int64, error)
	HandshakeNetworkGeneration() int64
	OpenTun(singTunOptionsJson, tunPlatformOptionsJson string) (int, error)
	FindConnectionOwner(ipProtocol int32, sourceAddress string, sourcePort int32, destinationAddress string, destinationPort int32) (int32, error)
	PackageNameByUid(uid int32) (string, error)
	UIDByPackageName(packageName string) (int32, error)
	WIFIState() string
}
