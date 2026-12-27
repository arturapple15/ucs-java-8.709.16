package com.ucs.server.game;

import com.ucs.server.data.GameData.DecoData;

import java.util.Map;

/**
 * Port of {@code Logic/Deco.cs}.
 */
public final class Deco extends GameObject {

    private final DecoData data;

    public Deco(DecoData data, Map<String, Object> raw, int defaultId) {
        super(raw, defaultId);
        this.data = data;
    }

    public Deco(DecoData data, int id, int x, int y) {
        super(data.globalId(), id, x, y);
        this.data = data;
    }

    public DecoData data() {
        return data;
    }
}
