package com.niefigger.hub.fmt.internal;

import androidx.annotation.NonNull;

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.ByteBufferOutput;

import org.jetbrains.annotations.NotNull;

import com.niefigger.hub.fmt.KryoConverters;
import com.niefigger.hub.util.JavaUtil;

/** Self-contained, versioned Auto Select definition. User import remains gated separately. */
public final class AutoSelectBean extends InternalBean {
    public String definition;
    // Import-only provenance. Never infer a source title from a renamed v1 row.
    public transient String originalDocumentName;
    public static final int MAX_DEFINITION_LENGTH = 4 * 1024 * 1024;

    @Override
    public void initializeDefaultValues() {
        super.initializeDefaultValues();
        if (definition == null) definition = "";
    }

    @Override
    public String displayName() {
        return JavaUtil.isNotBlank(name) ? name : "Auto Select";
    }

    @Override
    public void serialize(ByteBufferOutput output) {
        AutoSelectValidator.validate(this);
        output.writeInt(0);
        super.serialize(output);
        output.writeString(definition);
    }

    @Override
    public void deserialize(ByteBufferInput input) {
        if (input.readInt() != 0) throw new IllegalArgumentException("Unsupported Auto Select version");
        super.deserialize(input);
        definition = input.readString();
        if (definition == null || definition.isEmpty() || definition.length() > MAX_DEFINITION_LENGTH) {
            throw new IllegalArgumentException("Invalid Auto Select definition size");
        }
    }

    @Override
    public void deserializeFromBuffer(@NonNull ByteBufferInput input) {
        super.deserializeFromBuffer(input);
        // AbstractBean reads custom JSON after the protocol-specific fields.
        AutoSelectValidator.validate(this);
    }

    @NotNull
    @Override
    public String toString() { return "AutoSelectBean(redacted)"; }

    @NotNull
    @Override
    public AutoSelectBean clone() {
        return KryoConverters.deserializeBackup(new AutoSelectBean(), KryoConverters.serialize(this));
    }

    public static final Creator<AutoSelectBean> CREATOR = new CREATOR<AutoSelectBean>() {
        @NonNull
        @Override
        public AutoSelectBean newInstance() { return new AutoSelectBean(); }
        @Override
        public AutoSelectBean[] newArray(int size) { return new AutoSelectBean[size]; }
    };
}
