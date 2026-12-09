package com.niefigger.hub.proxy.legacy;

import androidx.annotation.NonNull;

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.ByteBufferOutput;

import org.jetbrains.annotations.NotNull;
import org.json.JSONObject;

import com.niefigger.hub.fmt.AbstractBean;
import com.niefigger.hub.fmt.KryoConverters;
import com.niefigger.hub.util.logging.Logs;

public class LegacyPluginBean extends AbstractBean {

    public String plgId;
    public String protocolId;
    public JSONObject sharedStorage = new JSONObject();

    @Override
    public void initializeDefaultValues() {
        super.initializeDefaultValues();
        if (protocolId == null) protocolId = "";
        if (plgId == null) plgId = "moe.matsuri.plugin.donotexist";
    }

    @Override
    public void serialize(ByteBufferOutput output) {
        output.writeInt(0);
        super.serialize(output);
        output.writeString(plgId);
        output.writeString(protocolId);
        output.writeString(sharedStorage.toString());
    }

    @Override
    public void deserialize(ByteBufferInput input) {
        int version = input.readInt();
        super.deserialize(input);
        plgId = input.readString();
        protocolId = input.readString();
        sharedStorage = tryParseJSON(input.readString());
    }

    @NotNull
    public static JSONObject tryParseJSON(String input) {
        JSONObject ret;
        try {
            ret = new JSONObject(input);
        } catch (Exception e) {
            ret = new JSONObject();
            Logs.INSTANCE.e(e);
        }
        return ret;
    }

    public String displayType() {
        return "invalid";
    }

    @Override
    public boolean canMapping() {
        return false;
    }

    @Override
    public boolean canICMPing() {
        return false;
    }

    @Override
    public boolean canTCPing() {
        return false;
    }

    @NotNull
    @Override
    public LegacyPluginBean clone() {
        return KryoConverters.deserialize(new LegacyPluginBean(), KryoConverters.serialize(this));
    }

    public static final Creator<LegacyPluginBean> CREATOR = new CREATOR<LegacyPluginBean>() {
        @NonNull
        @Override
        public LegacyPluginBean newInstance() {
            return new LegacyPluginBean();
        }

        @Override
        public LegacyPluginBean[] newArray(int size) {
            return new LegacyPluginBean[size];
        }
    };
}