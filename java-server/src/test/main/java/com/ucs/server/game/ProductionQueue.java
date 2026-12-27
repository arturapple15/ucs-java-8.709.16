package com.ucs.server.game;

import com.ucs.server.json.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Persistent production queue stored in a building's {@code unit_prod} JSON:
 * {@code {"unit_type":0|1,"t":remainingSeconds,"slots":[{"id":4000000,"cnt":1,"cooked":0}]}}.
 */
public final class ProductionQueue {

    public static final class Slot {
        private final int unitId;
        private int count;

        Slot(int unitId, int count) {
            this.unitId = unitId;
            this.count = count;
        }

        public int unitId() {
            return unitId;
        }

        public int count() {
            return count;
        }

        void setCount(int count) {
            this.count = count;
        }
    }

    private final boolean spellForge;
    private final List<Slot> slots = new ArrayList<>();
    private boolean hasTimer;
    private long trainingEnd;
    /** Multiplier (1 or boosted e.g. 4) used when the current timer end was computed. */
    private int timerBoostMultiplier = 1;

    ProductionQueue(boolean spellForge, Map<String, Object> raw, long nowSeconds) {
        this.spellForge = spellForge;
        if (raw == null) {
            return;
        }
        List<Object> slotArray = Json.getArray(raw, "slots");
        if (slotArray != null) {
            for (Object element : slotArray) {
                Map<String, Object> slotMap = Json.asObject(element);
                if (slotMap == null) {
                    continue;
                }
                int unitId = Json.getInt(slotMap, "id", 0);
                int count = Json.getInt(slotMap, "cnt", 0);
                if (unitId > 0 && count > 0) {
                    slots.add(new Slot(unitId, count));
                }
            }
        }
        if (!slots.isEmpty() && raw.get("t") != null) {
            long remaining = Math.max(0, Json.getLong(raw, "t", 0));
            this.hasTimer = true;
            this.trainingEnd = nowSeconds + remaining;
        }
    }

    public boolean isSpellForge() {
        return spellForge;
    }

    public List<Slot> slots() {
        return slots;
    }

    public boolean isEmpty() {
        return slots.isEmpty();
    }

    public boolean hasTimer() {
        return hasTimer;
    }

    public long trainingEnd() {
        return trainingEnd;
    }

    void startTimer(long endSeconds) {
        startTimer(endSeconds, 1);
    }

    void startTimer(long endSeconds, int boostMultiplier) {
        this.hasTimer = true;
        this.trainingEnd = endSeconds;
        this.timerBoostMultiplier = Math.max(1, boostMultiplier);
    }

    public int timerBoostMultiplier() {
        return timerBoostMultiplier;
    }

    void setTimerBoostMultiplier(int boostMultiplier) {
        this.timerBoostMultiplier = Math.max(1, boostMultiplier);
    }

    void clearTimer() {
        this.hasTimer = false;
        this.trainingEnd = 0;
        this.timerBoostMultiplier = 1;
    }

    void addUnits(int unitId, int count) {
        if (count <= 0) {
            return;
        }
        if (!slots.isEmpty()) {
            Slot last = slots.get(slots.size() - 1);
            if (last.unitId == unitId) {
                last.count += count;
                return;
            }
        }
        slots.add(new Slot(unitId, count));
    }

    /**
     * Removes up to {@code count} units of {@code unitId}. {@code preferredSlot} is used as a
     * starting hint (matching C# {@code RemoveUnit(cd, SlotId)}), then other slots are scanned.
     */
    int removeUnits(int unitId, int count, int preferredSlot) {
        if (count <= 0) {
            return 0;
        }
        int removed = 0;
        if (preferredSlot >= 0 && preferredSlot < slots.size()
                && slots.get(preferredSlot).unitId == unitId) {
            removed += removeFromSlot(preferredSlot, count);
        }
        int i = 0;
        while (i < slots.size() && removed < count) {
            if (slots.get(i).unitId == unitId) {
                removed += removeFromSlot(i, count - removed);
                // If the slot was removed, the next slot shifted into index i; otherwise it
                // still has the same unit and needs no further removal (count is reached).
            } else {
                i++;
            }
        }
        return removed;
    }

    private int removeFromSlot(int index, int count) {
        Slot slot = slots.get(index);
        int take = Math.min(slot.count, count);
        slot.count -= take;
        if (slot.count <= 0) {
            slots.remove(index);
        }
        return take;
    }
}
