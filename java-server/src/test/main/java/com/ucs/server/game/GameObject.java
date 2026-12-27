package com.ucs.server.game;

import com.ucs.server.json.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Base village object backed by its original JSON object so unknown fields (ammo, unit
 * production, attack modes, etc.) survive a load/save round-trip untouched.
 */
public abstract class GameObject {

    protected final Map<String, Object> json;
    protected int id;
    protected int dataId;
    protected int x;
    protected int y;
    protected final Map<Integer, int[]> layoutPositions = new LinkedHashMap<>();

    protected GameObject(Map<String, Object> raw, int defaultId) {
        this.json = raw == null ? new LinkedHashMap<>() : raw;
        this.dataId = Json.getInt(this.json, "data", 0);
        this.id = Json.getInt(this.json, "id", defaultId);
        this.x = Json.getInt(this.json, "x", 0);
        this.y = Json.getInt(this.json, "y", 0);
        this.json.putIfAbsent("data", dataId);
        this.json.putIfAbsent("id", id);
        for (int layout = 0; layout <= 5; layout++) {
            Object lx = json.get("l" + layout + "x");
            Object ly = json.get("l" + layout + "y");
            if (lx != null && ly != null) {
                layoutPositions.put(layout, new int[] {
                        Json.intValue(lx, x), Json.intValue(ly, y)});
            }
        }
    }

    protected GameObject(int dataId, int id, int x, int y) {
        this.json = new LinkedHashMap<>();
        this.dataId = dataId;
        this.id = id;
        this.x = x;
        this.y = y;
        syncBaseJson();
    }

    public int id() {
        return id;
    }

    public int dataId() {
        return dataId;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public void setPosition(int newX, int newY) {
        this.x = newX;
        this.y = newY;
    }

    public int[] layoutPosition(int layout) {
        int[] position = layoutPositions.get(layout);
        return position == null ? null : new int[] {position[0], position[1]};
    }

    public void setLayoutPosition(int layout, int newX, int newY) {
        if (layout < 0 || layout > 5) {
            return;
        }
        layoutPositions.put(layout, new int[] {newX, newY});
    }

    public void clearLayoutPosition(int layout) {
        layoutPositions.remove(layout);
    }

    /** Ensures the object has an active-layout entry after loading from JSON. */
    public void ensureActiveLayout(int activeLayout) {
        layoutPositions.put(activeLayout, new int[] {x, y});
    }

    /** Writes x/y for the active layout plus per-layout lNx/lNy coordinates. */
    public void applyLayoutForSave(int activeLayout) {
        int[] active = layoutPositions.get(activeLayout);
        if (active != null) {
            this.x = active[0];
            this.y = active[1];
        } else {
            layoutPositions.put(activeLayout, new int[] {x, y});
        }
        syncBaseJson();
        for (int layout = 0; layout <= 5; layout++) {
            int[] position = layoutPositions.get(layout);
            if (position == null) {
                json.remove("l" + layout + "x");
                json.remove("l" + layout + "y");
            } else {
                json.put("l" + layout + "x", position[0]);
                json.put("l" + layout + "y", position[1]);
            }
        }
    }

    protected void syncBaseJson() {
        json.put("data", dataId);
        json.put("id", id);
        json.put("x", x);
        json.put("y", y);
    }

    public Map<String, Object> toJsonMap(long nowSeconds) {
        syncBaseJson();
        return json;
    }
}
