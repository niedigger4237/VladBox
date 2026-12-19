package com.niefigger.hub.fmt.wireguard;

import androidx.annotation.NonNull;

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.ByteBufferOutput;

import org.jetbrains.annotations.NotNull;

import com.niefigger.hub.fmt.AbstractBean;
import com.niefigger.hub.fmt.KryoConverters;

public class WireGuardBean extends AbstractBean {

    public String localAddress;
    public String privateKey;
    public String peerPublicKey;
    public String peerPreSharedKey;
    // 0 = automatic initial tunnel MTU; positive values are explicit.
    public Integer mtu;
    public String reserved;

    // AmneziaWG (sing-box-extended). All empty / 0 => plain WireGuard.
    public Integer awgJc;
    public Integer awgJmin;
    public Integer awgJmax;
    public Integer awgS1;
    public Integer awgS2;
    public Integer awgS3;
    public Integer awgS4;
    public String awgH1;
    public String awgH2;
    public String awgH3;
    public String awgH4;
    public String awgIp;
    public String awgId;
    public String awgIb;
    public String awgI1;
    public String awgI2;
    public String awgI3;
    public String awgI4;
    public String awgI5;
    public String awgHpk;
    public String awgCpa;
    public String awgRekeyAfter;
    public String awgRekeyTimeout;
    public String awgRejectAfter;
    public String awgKeepaliveTimeout;
    public String awgMaxHandshake;
    public Boolean awgRandomTrailers;
    public Boolean awgDisableCookies;

    // Throne parity
    public Integer persistentKeepalive;
    public Boolean system;
    public Integer workers;
    public String udpTimeout;
    public String wgInterfaceName;
    public Integer wgListenPort;
    public String wgUdpMapping;
    public String wgUdpFiltering;
    public Integer wgUdpNatMax;
    public Integer wgBuffers;
    public Boolean wgDisablePauses;
    public String wgAllowedIps;
    public String wgExtraPeers;
    public String wgDialer;
    // Empty is the historical UDP default; proton_tcp is opt-in.
    public String wgTransport;
    // Legacy S14 storage metadata only. Never passed to NF Core.
    public String wgTcpByeDpiStrategy;
    public String wgStealthServerName;
    public Boolean wgStealthRecordFragment;
    public Integer wgStealthPadding;
    public Boolean wgStealthFragment;
    public String wgStealthFingerprint;
    public Integer wgStealthTimeout;

    /** Сбросить все параметры AmneziaWG (превратить в обычный WireGuard). */
    public void clearAmnezia() {
        awgJc = 0; awgJmin = 0; awgJmax = 0; awgS1 = 0; awgS2 = 0; awgS3 = 0; awgS4 = 0;
        awgH1 = ""; awgH2 = ""; awgH3 = ""; awgH4 = "";
        awgIp = ""; awgId = ""; awgIb = "";
        awgI1 = ""; awgI2 = ""; awgI3 = ""; awgI4 = ""; awgI5 = "";
        awgHpk = ""; awgCpa = ""; awgRekeyAfter = ""; awgRekeyTimeout = ""; awgRejectAfter = "";
        awgKeepaliveTimeout = ""; awgMaxHandshake = "";
        awgRandomTrailers = false; awgDisableCookies = false;
    }

    @Override
    public void initializeDefaultValues() {
        super.initializeDefaultValues();
        if (localAddress == null) localAddress = "";
        if (privateKey == null) privateKey = "";
        if (peerPublicKey == null) peerPublicKey = "";
        if (peerPreSharedKey == null) peerPreSharedKey = "";
        if (mtu == null) mtu = 1280;
        if (reserved == null) reserved = "";
        if (awgJc == null) awgJc = 0;
        if (awgJmin == null) awgJmin = 0;
        if (awgJmax == null) awgJmax = 0;
        if (awgS1 == null) awgS1 = 0;
        if (awgS2 == null) awgS2 = 0;
        if (awgS3 == null) awgS3 = 0;
        if (awgS4 == null) awgS4 = 0;
        if (awgH1 == null) awgH1 = "";
        if (awgH2 == null) awgH2 = "";
        if (awgH3 == null) awgH3 = "";
        if (awgH4 == null) awgH4 = "";
        if (awgIp == null) awgIp = "";
        if (awgId == null) awgId = "";
        if (awgIb == null) awgIb = "";
        if (awgI1 == null) awgI1 = "";
        if (awgI2 == null) awgI2 = "";
        if (awgI3 == null) awgI3 = "";
        if (awgI4 == null) awgI4 = "";
        if (awgI5 == null) awgI5 = "";
        if (awgHpk == null) awgHpk = "";
        if (awgCpa == null) awgCpa = "";
        if (awgRekeyAfter == null) awgRekeyAfter = "";
        if (awgRekeyTimeout == null) awgRekeyTimeout = "";
        if (awgRejectAfter == null) awgRejectAfter = "";
        if (awgKeepaliveTimeout == null) awgKeepaliveTimeout = "";
        if (awgMaxHandshake == null) awgMaxHandshake = "";
        if (awgRandomTrailers == null) awgRandomTrailers = false;
        if (awgDisableCookies == null) awgDisableCookies = false;
        if (persistentKeepalive == null) persistentKeepalive = 25;
        if (system == null) system = false;
        if (workers == null) workers = 0;
        if (udpTimeout == null) udpTimeout = "";
        if (wgInterfaceName == null) wgInterfaceName = "";
        if (wgListenPort == null) wgListenPort = 0;
        if (wgUdpMapping == null) wgUdpMapping = "";
        if (wgUdpFiltering == null) wgUdpFiltering = "";
        if (wgUdpNatMax == null) wgUdpNatMax = 0;
        if (wgBuffers == null) wgBuffers = 0;
        if (wgDisablePauses == null) wgDisablePauses = false;
        if (wgAllowedIps == null) wgAllowedIps = "0.0.0.0/0, ::/0";
        if (wgExtraPeers == null) wgExtraPeers = "";
        if (wgDialer == null) wgDialer = "";
        if (wgTransport == null) wgTransport = "";
        if (wgTcpByeDpiStrategy == null) wgTcpByeDpiStrategy = "";
        if (wgStealthServerName == null) wgStealthServerName = "";
        if (wgStealthRecordFragment == null) wgStealthRecordFragment = false;
        if (wgStealthPadding == null) wgStealthPadding = 0;
        if (wgStealthFragment == null) wgStealthFragment = false;
        if (wgStealthFingerprint == null) wgStealthFingerprint = "";
        if (wgStealthTimeout == null) wgStealthTimeout = 0;
    }

    /** true when any AmneziaWG obfuscation parameter is set */
    public boolean isAmnezia() {
        return awgJc > 0 || awgJmin > 0 || awgJmax > 0
                || awgS1 > 0 || awgS2 > 0 || awgS3 > 0 || awgS4 > 0
                || !awgH1.isEmpty() || !awgH2.isEmpty() || !awgH3.isEmpty() || !awgH4.isEmpty()
                || !awgIp.isEmpty() || !awgId.isEmpty() || !awgIb.isEmpty()
                || !awgI1.isEmpty() || !awgI2.isEmpty() || !awgI3.isEmpty()
                || !awgI4.isEmpty() || !awgI5.isEmpty() || is31();
    }

    /** true when any Amnezia 3.1 parameter is set */
    public boolean is31() {
        return !awgHpk.isEmpty() || !awgCpa.isEmpty() || !awgRekeyAfter.isEmpty() || !awgRekeyTimeout.isEmpty()
                || !awgRejectAfter.isEmpty() || !awgKeepaliveTimeout.isEmpty() || !awgMaxHandshake.isEmpty()
                || awgRandomTrailers || awgDisableCookies;
    }

    @Override
    public void serialize(ByteBufferOutput output) {
        boolean s14Strategy = wgTcpByeDpiStrategy != null && !wgTcpByeDpiStrategy.isEmpty();
        output.writeInt(s14Strategy ? 13 : 12);
        super.serialize(output);
        output.writeString(localAddress);
        output.writeString(privateKey);
        output.writeString(peerPublicKey);
        output.writeString(peerPreSharedKey);
        output.writeInt(mtu);
        output.writeString(reserved);
        // version 3: AmneziaWG
        output.writeInt(awgJc);
        output.writeInt(awgJmin);
        output.writeInt(awgJmax);
        output.writeInt(awgS1);
        output.writeInt(awgS2);
        output.writeInt(awgS3);
        output.writeInt(awgS4);
        output.writeString(awgH1);
        output.writeString(awgH2);
        output.writeString(awgH3);
        output.writeString(awgH4);
        output.writeString(awgI1);
        output.writeString(awgI2);
        output.writeString(awgI3);
        output.writeString(awgI4);
        output.writeString(awgI5);
        // version 4: Amnezia 3.1
        output.writeString(awgHpk);
        output.writeString(awgCpa);
        output.writeString(awgRekeyAfter);
        output.writeString(awgRekeyTimeout);
        output.writeString(awgRejectAfter);
        output.writeString(awgKeepaliveTimeout);
        output.writeString(awgMaxHandshake);
        output.writeBoolean(awgRandomTrailers);
        output.writeBoolean(awgDisableCookies);
        // version 5
        output.writeInt(persistentKeepalive);
        output.writeBoolean(system);
        output.writeInt(workers);
        output.writeString(udpTimeout);
        output.writeString(wgInterfaceName);
        output.writeInt(wgListenPort);
        output.writeString(wgUdpMapping);
        output.writeString(wgUdpFiltering);
        output.writeInt(wgUdpNatMax);
        output.writeInt(wgBuffers);
        output.writeBoolean(wgDisablePauses);
        output.writeString(wgAllowedIps);
        output.writeString(wgExtraPeers);
        output.writeString(wgDialer);
        output.writeString(wgTransport);
        output.writeString(wgStealthServerName);
        output.writeBoolean(wgStealthRecordFragment);
        output.writeInt(wgStealthPadding);
        output.writeBoolean(wgStealthFragment);
        output.writeString(wgStealthFingerprint);
        output.writeInt(wgStealthTimeout);
        // version 12: declarative NF Core I1 profile (append-only)
        output.writeString(awgIp);
        output.writeString(awgId);
        output.writeString(awgIb);
        if (s14Strategy) output.writeString(wgTcpByeDpiStrategy);
    }

    @Override
    public void deserialize(ByteBufferInput input) {
        int version = input.readInt();
        super.deserialize(input);
        localAddress = input.readString();
        privateKey = input.readString();
        peerPublicKey = input.readString();
        peerPreSharedKey = input.readString();
        mtu = input.readInt();
        reserved = input.readString();
        if (version >= 3) {
            awgJc = input.readInt();
            awgJmin = input.readInt();
            awgJmax = input.readInt();
            awgS1 = input.readInt();
            awgS2 = input.readInt();
            awgS3 = input.readInt();
            awgS4 = input.readInt();
            awgH1 = input.readString();
            awgH2 = input.readString();
            awgH3 = input.readString();
            awgH4 = input.readString();
            awgI1 = input.readString();
            awgI2 = input.readString();
            awgI3 = input.readString();
            awgI4 = input.readString();
            awgI5 = input.readString();
        }
        if (version >= 4) {
            awgHpk = input.readString();
            awgCpa = input.readString();
            awgRekeyAfter = input.readString();
            awgRekeyTimeout = input.readString();
            awgRejectAfter = input.readString();
            awgKeepaliveTimeout = input.readString();
            awgMaxHandshake = input.readString();
            awgRandomTrailers = input.readBoolean();
            awgDisableCookies = input.readBoolean();
        }
        if (version >= 5) {
            persistentKeepalive = input.readInt();
            system = input.readBoolean();
            workers = input.readInt();
            udpTimeout = input.readString();
        }
        if (version >= 6) {
            wgInterfaceName = input.readString();
            wgListenPort = input.readInt();
            wgUdpMapping = input.readString();
            wgUdpFiltering = input.readString();
            wgUdpNatMax = input.readInt();
            wgBuffers = input.readInt();
            wgDisablePauses = input.readBoolean();
            wgAllowedIps = input.readString();
            wgExtraPeers = input.readString();
        }
        if (version >= 7) wgDialer = input.readString();
        if (version >= 8) wgTransport = input.readString();
        if (version >= 9) wgStealthServerName = input.readString();
        if (version >= 10) wgStealthRecordFragment = input.readBoolean();
        if (version >= 11) {
            wgStealthPadding = input.readInt();
            wgStealthFragment = input.readBoolean();
            wgStealthFingerprint = input.readString();
            wgStealthTimeout = input.readInt();
        }
        if (version >= 12) {
            awgIp = input.readString();
            awgId = input.readString();
            awgIb = input.readString();
        }
        wgTcpByeDpiStrategy = version >= 13 ? input.readString() : "";
    }

    @Override
    public boolean canTCPing() {
        return false;
    }

    @NotNull
    @Override
    public WireGuardBean clone() {
        return KryoConverters.deserialize(new WireGuardBean(), KryoConverters.serialize(this));
    }

    public static final Creator<WireGuardBean> CREATOR = new CREATOR<WireGuardBean>() {
        @NonNull
        @Override
        public WireGuardBean newInstance() {
            return new WireGuardBean();
        }

        @Override
        public WireGuardBean[] newArray(int size) {
            return new WireGuardBean[size];
        }
    };
}
