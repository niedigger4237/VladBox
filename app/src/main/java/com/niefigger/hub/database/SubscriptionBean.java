package com.niefigger.hub.database;

import androidx.annotation.NonNull;

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.ByteBufferOutput;

import java.util.ArrayList;
import java.util.List;

import com.niefigger.hub.fmt.Serializable;

public class SubscriptionBean extends Serializable {

    public static final int FORMAT_AUTO = 0;
    public static final int FORMAT_XRAY_JSON = 1;

    public Integer type;
    public Integer responseFormat;
    // Local subscription state only. Never accepted from share links.
    public int selectionMode;
    public int loopbackMode;
    public String generalSelection = "";
    public String link;
    public String token;
    public Boolean forceResolve;
    public Boolean deduplication;
    public Boolean updateWhenConnectedOnly;
    public String customUserAgent;
    public String requestHeaders;
    public Boolean sendDeviceId;
    // True only for pre-pseudonym records whose HWID may already be registered.
    public Boolean legacyDeviceId;
    public Boolean sendDeviceInfo;
    public Boolean autoUpdate;
    public Integer autoUpdateDelay;
    public Integer lastUpdated;

    // SIP008

    public Long bytesUsed;
    public Long bytesRemaining;

    // Open Online Config

    public String username;
    public Integer expiryDate;
    public List<String> protocols;


    // https://github.com/crossutility/Quantumult/blob/master/extra-subscription-feature.md

    public String subscriptionUserinfo;

    public SubscriptionBean() {
    }

    @Override
    public void serializeToBuffer(ByteBufferOutput output) {
        int format = responseFormat == null ? FORMAT_AUTO : responseFormat;
        if (format != FORMAT_AUTO && format != FORMAT_XRAY_JSON) throw new IllegalArgumentException("Invalid subscription response format");
        boolean managed = selectionMode != 0 || loopbackMode != 0 || !generalSelection.isEmpty();
        boolean extended = managed || format != FORMAT_AUTO || (requestHeaders != null && !requestHeaders.isEmpty())
                || Boolean.TRUE.equals(sendDeviceId) || Boolean.TRUE.equals(sendDeviceInfo)
                || Boolean.TRUE.equals(legacyDeviceId);
        output.writeInt(managed ? 5 : format != FORMAT_AUTO ? 4 : extended ? 3 : 1);

        output.writeInt(type);

        output.writeString(link);

        output.writeBoolean(forceResolve);
        output.writeBoolean(deduplication);
        output.writeBoolean(updateWhenConnectedOnly);
        output.writeString(customUserAgent);
        output.writeBoolean(autoUpdate);
        output.writeInt(autoUpdateDelay);
        output.writeInt(lastUpdated);

        output.writeString(subscriptionUserinfo);
        if (extended) {
            output.writeString(requestHeaders);
            output.writeBoolean(Boolean.TRUE.equals(sendDeviceId));
            output.writeBoolean(Boolean.TRUE.equals(sendDeviceInfo));
            output.writeBoolean(Boolean.TRUE.equals(legacyDeviceId));
        }
        if (managed || format != FORMAT_AUTO) output.writeInt(format);
        if (managed) {
            output.writeInt(selectionMode);
            output.writeInt(loopbackMode);
            output.writeString(generalSelection);
        }
    }

    public void serializeForShare(ByteBufferOutput output) {
        output.writeInt(0);

        output.writeInt(type);

        output.writeString(link);

        output.writeBoolean(forceResolve);
        output.writeBoolean(deduplication);
        output.writeBoolean(updateWhenConnectedOnly);
        output.writeString(customUserAgent);
    }

    @Override
    public void deserializeFromBuffer(ByteBufferInput input) {
        int version = input.readInt();
        if (version < 0 || version > 5) throw new IllegalArgumentException("Unsupported subscription version");

        type = input.readInt();
        link = input.readString();
        forceResolve = input.readBoolean();
        deduplication = input.readBoolean();
        updateWhenConnectedOnly = input.readBoolean();
        customUserAgent = input.readString();
        autoUpdate = input.readBoolean();
        autoUpdateDelay = input.readInt();
        lastUpdated = input.readInt();
        subscriptionUserinfo = input.readString();
        if (version >= 2) {
            requestHeaders = input.readString();
            sendDeviceId = input.readBoolean();
            sendDeviceInfo = input.readBoolean();
            legacyDeviceId = version == 2 ? sendDeviceId : input.readBoolean();
        } else {
            requestHeaders = "";
            sendDeviceId = false;
            sendDeviceInfo = false;
            legacyDeviceId = false;
        }
        responseFormat = version >= 4 ? input.readInt() : FORMAT_AUTO;
        selectionMode = version >= 5 ? input.readInt() : 0;
        loopbackMode = version >= 5 ? input.readInt() : 0;
        generalSelection = version >= 5 ? input.readString() : "";
        if (selectionMode < 0 || selectionMode > 4 || loopbackMode < 0 || loopbackMode > 2 ||
                generalSelection == null || (!generalSelection.isEmpty() &&
                !java.util.UUID.fromString(generalSelection).toString().equals(generalSelection)))
            throw new IllegalArgumentException("Invalid local selection settings");
        if (responseFormat != FORMAT_AUTO && responseFormat != FORMAT_XRAY_JSON) throw new IllegalArgumentException("Invalid subscription response format");
    }

    public void deserializeFromShare(ByteBufferInput input) {
        int version = input.readInt();
        com.niefigger.hub.fmt.KryoConverters.checkShareVersion(input, version, 0);

        type = input.readInt();
        link = input.readString();
        forceResolve = input.readBoolean();
        deduplication = input.readBoolean();
        updateWhenConnectedOnly = input.readBoolean();
        customUserAgent = input.readString();
        responseFormat = FORMAT_AUTO;
    }

    @Override
    public void initializeDefaultValues() {
        if (type == null) type = 0;
        if (responseFormat == null) responseFormat = FORMAT_AUTO;
        if (link == null) link = "";
        if (token == null) token = "";
        if (forceResolve == null) forceResolve = false;
        if (deduplication == null) deduplication = false;
        if (updateWhenConnectedOnly == null) updateWhenConnectedOnly = false;
        if (customUserAgent == null) customUserAgent = "";
        if (requestHeaders == null) requestHeaders = "";
        if (sendDeviceId == null) sendDeviceId = false;
        if (legacyDeviceId == null) legacyDeviceId = false;
        if (sendDeviceInfo == null) sendDeviceInfo = false;
        if (autoUpdate == null) autoUpdate = false;
        if (autoUpdateDelay == null) autoUpdateDelay = 1440;
        if (lastUpdated == null) lastUpdated = 0;

        if (bytesUsed == null) bytesUsed = 0L;
        if (bytesRemaining == null) bytesRemaining = 0L;

        if (username == null) username = "";
        if (expiryDate == null) expiryDate = 0;
        if (protocols == null) protocols = new ArrayList<>();
    }

    public static final Creator<SubscriptionBean> CREATOR = new CREATOR<SubscriptionBean>() {
        @NonNull
        @Override
        public SubscriptionBean newInstance() {
            return new SubscriptionBean();
        }

        @Override
        public SubscriptionBean[] newArray(int size) {
            return new SubscriptionBean[size];
        }
    };

}
