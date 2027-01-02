package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.TrapData;
import com.ucs.server.json.Json;
import com.ucs.server.model.PlayerState;

import java.util.Map;

/**
 * Port of {@code Logic/Trap.cs} + the construction timer behavior inherited from
 * {@code ConstructionItem}. Traps are loaded from {@code village.traps} and created by
 * command 510 {@code BuyTrapCommand}; the first construction level is level 0.
 */
public final class Trap extends GameObject {

    private final TrapData data;
    private int level;
    private boolean constructing;
    private long constructionEnd;

    public Trap(TrapData data, Map<String, Object> raw, int defaultId, long nowSeconds) {
        super(raw, defaultId);
        this.data = data;
        this.level = Json.getInt(json, "lvl", 0);
        if (json.containsKey("const_t") && json.get("const_t") != null) {
            this.constructing = true;
            long remaining = Math.max(0L, Json.getLong(json, "const_t", 0L));
            this.constructionEnd = saturatingAdd(nowSeconds, remaining);
        }
    }

    public Trap(TrapData data, int id, int x, int y) {
        super(data.globalId(), id, x, y);
        this.data = data;
        this.level = -1;
        json.put("lvl", level);
    }

    public TrapData data() {
        return data;
    }

    public int level() {
        return level;
    }

    public boolean isConstructing() {
        return constructing;
    }

    public long constructionEnd() {
        return constructionEnd;
    }

    public void allocateOnLoad(WorkerManager workers) {
        if (constructing) {
            workers.allocate(id);
        }
    }

    /** Port of {@code ConstructionItem.StartConstructing(newX, newY)}. */
    public boolean startConstructing(int newX, int newY, long nowSeconds,
                                     PlayerState player, WorkerManager workers, GameData gameData) {
        this.x = newX;
        this.y = newY;
        int constructionTime = data.constructionTimeAt(Math.max(0, level + 1));
        if (constructionTime < 1) {
            finishConstruction(nowSeconds, player, workers, gameData);
            return true;
        }
        this.constructing = true;
        this.constructionEnd = saturatingAdd(nowSeconds, constructionTime);
        workers.allocate(id);
        return false;
    }

    /** Port of {@code ConstructionItem.FinishConstruction()} for a trap. */
    public void finishConstruction(long nowSeconds, PlayerState player, WorkerManager workers,
                                   GameData gameData) {
        this.level = level + 1;
        this.constructing = false;
        this.constructionEnd = 0L;
        json.put("lvl", level);
        json.remove("const_t");
        workers.deallocate(id);
        if (player != null && gameData != null) {
            int constructionTime = data.constructionTimeAt(Math.max(0, level));
            int exp = (int) Math.sqrt(Math.max(0, constructionTime));
            player.addExperience(exp, gameData);
            player.markDirty();
        }
    }

    public void cancelConstruction(WorkerManager workers) {
        this.constructing = false;
        this.constructionEnd = 0L;
        workers.deallocate(id);
    }

    /** Port of {@code ConstructionItem.SpeedUpConstruction()}. */
    public boolean speedUpConstruction(long nowSeconds, PlayerState player, WorkerManager workers,
                                       GameData gameData) {
        if (!constructing) {
            return false;
        }
        int remainingSeconds = (int) Math.max(0L,
                Math.min(Integer.MAX_VALUE, constructionEnd - nowSeconds));
        int cost = gameData.speedUpCost(remainingSeconds);
        if (!player.hasEnoughDiamonds(cost)) {
            return false;
        }
        finishConstruction(nowSeconds, player, workers, gameData);
        if (cost > 0) {
            player.useDiamonds(cost);
        }
        return true;
    }

    public boolean tick(long nowSeconds, PlayerState player, WorkerManager workers, GameData gameData) {
        if (constructing && nowSeconds >= constructionEnd) {
            finishConstruction(nowSeconds, player, workers, gameData);
            return true;
        }
        return false;
    }

    @Override
    public Map<String, Object> toJsonMap(long nowSeconds) {
        syncBaseJson();
        json.put("lvl", level);
        if (constructing) {
            json.put("const_t", (int) Math.max(0L,
                    Math.min(Integer.MAX_VALUE, constructionEnd - nowSeconds)));
        } else {
            json.remove("const_t");
        }
        return json;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            return b > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
    }
}
