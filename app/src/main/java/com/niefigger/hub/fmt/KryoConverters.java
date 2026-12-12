package com.niefigger.hub.fmt;

import androidx.room.TypeConverter;

import com.esotericsoftware.kryo.KryoException;
import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.ByteBufferOutput;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import com.niefigger.hub.database.SubscriptionBean;
import com.niefigger.hub.fmt.http.HttpBean;
import com.niefigger.hub.fmt.hysteria.HysteriaBean;
import com.niefigger.hub.fmt.internal.ChainBean;
import com.niefigger.hub.fmt.internal.AutoSelectBean;
import com.niefigger.hub.fmt.mieru.MieruBean;
import com.niefigger.hub.fmt.naive.NaiveBean;
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean;
import com.niefigger.hub.fmt.anytls.AnyTLSBean;
import com.niefigger.hub.fmt.shadowtls.ShadowTLSBean;
import com.niefigger.hub.fmt.socks.SOCKSBean;
import com.niefigger.hub.fmt.ssh.SSHBean;
import com.niefigger.hub.fmt.trojan.TrojanBean;
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean;
import com.niefigger.hub.fmt.tuic.TuicBean;
import com.niefigger.hub.fmt.v2ray.VMessBean;
import com.niefigger.hub.fmt.wireguard.WireGuardBean;
import com.niefigger.hub.util.serialization.KryosKt;
import com.niefigger.hub.util.logging.Logs;
import com.niefigger.hub.fmt.config.ConfigBean;
import com.niefigger.hub.proxy.legacy.LegacyPluginBean;
import com.niefigger.hub.util.JavaUtil;

public class KryoConverters {

    private static final byte[] NULL = new byte[0];

    @TypeConverter
    public static byte[] serialize(Serializable bean) {
        if (bean == null) return NULL;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteBufferOutput buffer = KryosKt.byteBuffer(out);
        bean.serializeToBuffer(buffer);
        buffer.flush();
        buffer.close();
        return out.toByteArray();
    }

    // Backup decoding is scoped to this synchronous call, including nested
    // protocol beans decoded by ProxyEntity. Database reads remain forgiving.
    // Kryo allocates its UTF-8 buffer from this prefix before checking the remaining record.
    private static final class AutoSelectInput extends ByteBufferInput {
        AutoSelectInput(byte[] bytes) { super(bytes); }

        @Override
        public int readVarIntFlag(boolean optimizePositive) {
            int count = super.readVarIntFlag(optimizePositive);
            if (count < 0 || count > AutoSelectBean.MAX_DEFINITION_LENGTH + 1 ||
                    count > limit() - position() + 1)
                throw new IllegalArgumentException("Invalid Auto Select string length");
            return count;
        }
    }

    private static final ThreadLocal<Boolean> strictBackup = new ThreadLocal<>();

    public static <T extends Serializable> T deserializeBackup(T bean, byte[] bytes) {
        Boolean previous = strictBackup.get();
        strictBackup.set(true);
        try {
            return deserialize(bean, bytes);
        } finally {
            if (previous == null) strictBackup.remove();
            else strictBackup.set(previous);
        }
    }

    public static <T extends Serializable> T deserialize(T bean, byte[] bytes) {
        if (Boolean.TRUE.equals(strictBackup.get())) {
            if (bytes == null || bytes.length < 4) throw new IllegalArgumentException("Truncated backup record");
            ByteBufferInput strict = bean instanceof AutoSelectBean
                    ? new AutoSelectInput(bytes) : new ByteBufferInput(bytes);
            try {
                bean.deserializeFromBuffer(strict);
                if (strict.position() != bytes.length)
                    throw new IllegalArgumentException("Trailing backup record data");
                bean.initializeDefaultValues();
                return bean;
            } finally {
                strict.close();
            }
        }
        if (bytes == null) return bean;
        ByteArrayInputStream input = new ByteArrayInputStream(bytes);
        ByteBufferInput buffer = KryosKt.byteBuffer(input);
        try {
            bean.deserializeFromBuffer(buffer);
        } catch (KryoException e) {
            Logs.INSTANCE.w(e);
        }
        bean.initializeDefaultValues();
        return bean;
    }

    // External SN links must not use the forgiving database migration path.
    private static final class StrictShareInput extends ByteBufferInput {
        StrictShareInput(byte[] bytes) { super(bytes); }
    }

    public static void checkShareVersion(ByteBufferInput input, int version, int maxVersion) {
        if ((input instanceof StrictShareInput || input instanceof AutoSelectInput) && (version < 0 || version > maxVersion)) {
            throw new IllegalArgumentException("Unsupported SN serialization version");
        }
    }

    public static <T extends Serializable> T deserializeShare(T bean, byte[] bytes, int maxVersion) {
        if (bytes == null || bytes.length < 4) throw new IllegalArgumentException("Empty or truncated SN profile");
        StrictShareInput input = new StrictShareInput(bytes);
        try {
            checkShareVersion(input, input.readInt(), maxVersion);
            input.setPosition(0);
            bean.deserializeFromBuffer(input);
            if (input.position() != bytes.length) {
                throw new IllegalArgumentException("Trailing SN profile data");
            }
            // Do not let defaults conceal an empty or invalid endpoint.
            if (bean instanceof AbstractBean) {
                AbstractBean profile = (AbstractBean) bean;
                if (profile.serverAddress == null || profile.serverAddress.trim().isEmpty()
                        || profile.serverPort == null || profile.serverPort < 1 || profile.serverPort > 65535) {
                    // Hysteria uses serverPorts instead of serverPort.
                    if (!(profile instanceof HysteriaBean) || profile.serverAddress == null
                            || profile.serverAddress.trim().isEmpty()) {
                        throw new IllegalArgumentException("Invalid SN profile endpoint");
                    }
                }
            }
            bean.initializeDefaultValues();
            return bean;
        } finally {
            input.close();
        }
    }

    @TypeConverter
    public static SOCKSBean socksDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new SOCKSBean(), bytes);
    }

    @TypeConverter
    public static HttpBean httpDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new HttpBean(), bytes);
    }

    @TypeConverter
    public static ShadowsocksBean shadowsocksDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new ShadowsocksBean(), bytes);
    }

    @TypeConverter
    public static AutoSelectBean autoSelectDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        // This new type has no legacy payload versions or permissive recovery path.
        if (bytes.length > 4 * AutoSelectBean.MAX_DEFINITION_LENGTH)
            throw new IllegalArgumentException("Auto Select record exceeds limit");
        return deserializeBackup(new AutoSelectBean(), bytes);
    }

    @TypeConverter
    public static ConfigBean configDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new ConfigBean(), bytes);
    }

    @TypeConverter
    public static VMessBean vmessDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new VMessBean(), bytes);
    }

    @TypeConverter
    public static TrojanBean trojanDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new TrojanBean(), bytes);
    }

    @TypeConverter
    public static TrojanGoBean trojanGoDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new TrojanGoBean(), bytes);
    }

    @TypeConverter
    public static MieruBean mieruDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new MieruBean(), bytes);
    }

    @TypeConverter
    public static NaiveBean naiveDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new NaiveBean(), bytes);
    }

    @TypeConverter
    public static HysteriaBean hysteriaDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new HysteriaBean(), bytes);
    }

    @TypeConverter
    public static SSHBean sshDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new SSHBean(), bytes);
    }

    @TypeConverter
    public static WireGuardBean wireguardDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new WireGuardBean(), bytes);
    }

    @TypeConverter
    public static TuicBean tuicDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new TuicBean(), bytes);
    }

    @TypeConverter
    public static ShadowTLSBean shadowTLSDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new ShadowTLSBean(), bytes);
    }

    @TypeConverter
    public static AnyTLSBean anyTLSDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new AnyTLSBean(), bytes);
    }


    @TypeConverter
    public static ChainBean chainDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new ChainBean(), bytes);
    }

    @TypeConverter
    public static LegacyPluginBean nekoDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new LegacyPluginBean(), bytes);
    }

    @TypeConverter
    public static SubscriptionBean subscriptionDeserialize(byte[] bytes) {
        if (JavaUtil.isEmpty(bytes)) return null;
        return deserialize(new SubscriptionBean(), bytes);
    }

}
