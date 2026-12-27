package com.ucs.server.game;

import com.ucs.server.data.GameData.ObstacleData;
import com.ucs.server.json.Json;

import java.util.Map;

/**
 * Port of {@code Logic/Obstacle.cs} needed for {@code 507 ClearObstacle}, speed-up and ticking.
 *
 * <p>Reward handling (XP, diamond sequence/Gem Box and the Nice and Tidy achievement) is kept in
 * {@link Village#completeObstacle(Obstacle)} so it can use the village-wide obstacle clear
 * counter before it is incremented and remove the obstacle from the village list.</p>
 */
public final class Obstacle extends GameObject {

    public static final int GEM_BOX_GLOBAL_ID = 8_000_030;
    public static final int GEM_BOX_DIAMONDS = 25;

    /** Supercell cyclic obstacle gem rewards for non-Gem-Box obstacles. */
    public static final int[] GEM_REWARD_SEQUENCE = {
            6, 0, 4, 5, 1, 3, 2, 0, 0, 5, 1, 0, 3, 4, 0, 0, 5, 0, 1, 0
    };

    private final ObstacleData data;
    private boolean clearing;
    private double clearEndSeconds;

    public Obstacle(ObstacleData data, Map<String, Object> raw, int defaultId, long nowSeconds) {
        super(raw, defaultId);
        this.data = data;
        if (json.containsKey("clear_t") && json.get("clear_t") != null) {
            this.clearing = true;
            long remaining = Math.max(0, Json.getLong(json, "clear_t", 0));
            this.clearEndSeconds = nowSeconds + remaining;
        }
    }

    public ObstacleData data() {
        return data;
    }

    public boolean isClearing() {
        return clearing;
    }

    public void cancelClearing(WorkerManager workers) {
        this.clearing = false;
        this.clearEndSeconds = 0;
        workers.deallocate(id);
    }

    public double clearEndSeconds() {
        return clearEndSeconds;
    }

    public int remainingSeconds(long nowSeconds) {
        if (!clearing) {
            return 0;
        }
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, Math.ceil(clearEndSeconds - nowSeconds)));
    }

    public void allocateOnLoad(WorkerManager workers) {
        if (clearing) {
            workers.allocate(id);
        }
    }

    /**
     * Port of {@code Obstacle.StartClearing()}. Returns {@code true} when the obstacle has no
     * timer ({@code ClearTimeSeconds <= 0}) and must be finished immediately by the caller.
     */
    public boolean startClearing(long nowSeconds, WorkerManager workers) {
        double constructionTime = data.clearTimeSeconds() - 0.5;
        if (constructionTime < 1) {
            this.clearing = false;
            this.clearEndSeconds = 0;
            return true;
        }
        this.clearing = true;
        this.clearEndSeconds = nowSeconds + constructionTime;
        workers.allocate(id);
        return false;
    }

    /** Port of the timer completion part of {@code Obstacle.ClearingFinished()}. */
    public void finishClearing(WorkerManager workers) {
        this.clearing = false;
        this.clearEndSeconds = 0;
        workers.deallocate(id);
    }

    public boolean tick(double nowSeconds) {
        return clearing && nowSeconds >= clearEndSeconds;
    }

    @Override
    public Map<String, Object> toJsonMap(long nowSeconds) {
        syncBaseJson();
        if (clearing) {
            json.put("clear_t", (int) Math.max(0, Math.min(Integer.MAX_VALUE, clearEndSeconds - nowSeconds)));
        } else {
            json.remove("clear_t");
        }
        return json;
    }
}
