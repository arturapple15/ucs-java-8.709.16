package com.ucs.server.game;

import com.ucs.server.json.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Ready-made village presets used for offline multiplayer matchmaking when no other stored
 * player fits the attacker's Town Hall level. Mirrors the C# starting homes plus the TH11
 * template used for the default player.
 */
public final class OfflineVillageTemplates {

    public record Template(String name, int townHallLevel, String villageJson) {
    }

    private static final String[] RESOURCES = {
            "/offlinedata/level-th11.json",
            "/offlinedata/starting_home.json",
            "/offlinedata/starting_home_1.json",
            "/offlinedata/starting_home_2.json",
            "/offlinedata/starting_home_3.json",
            "/offlinedata/starting_home_4.json",
            "/offlinedata/starting_home_with_obstacles.json"
    };

    private static volatile List<Template> cached;

    private OfflineVillageTemplates() {
    }

    public static List<Template> all() {
        List<Template> templates = cached;
        if (templates != null) {
            return templates;
        }
        synchronized (OfflineVillageTemplates.class) {
            if (cached == null) {
                cached = load();
            }
            return cached;
        }
    }

    private static List<Template> load() {
        List<Template> templates = new ArrayList<>();
        for (String resource : RESOURCES) {
            String json = readResource(resource);
            if (json == null) {
                continue;
            }
            String name = resource.substring(resource.lastIndexOf('/') + 1);
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                name = name.substring(0, dot);
            }
            templates.add(new Template(name, townHallLevel(json), json));
        }
        return com.ucs.server.util.Compat.copyList(templates);
    }

    private static String readResource(String path) {
        try (InputStream in = OfflineVillageTemplates.class.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            return new String(com.ucs.server.util.IoCompat.readAllBytes(in), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    public static int townHallLevel(String villageJson) {
        try {
            Map<String, Object> root = Json.parseObject(villageJson);
            List<Object> buildings = Json.getArray(root, "buildings");
            if (buildings == null) {
                return 0;
            }
            for (Object element : buildings) {
                Map<String, Object> building = Json.asObject(element);
                if (building != null && Json.getInt(building, "data", 0) == 1_000_001) {
                    return Json.getInt(building, "lvl", 0);
                }
            }
        } catch (RuntimeException ignored) {
            // Malformed template: treat as lowest Town Hall.
        }
        return 0;
    }

    /** Picks a random template within +-2 Town Hall levels of the player, or the closest one. */
    public static Template pick(int playerTownHallLevel, Random random) {
        List<Template> all = all();
        if (all.isEmpty()) {
            throw new IllegalStateException("No offline village templates are available");
        }
        List<Template> matching = new ArrayList<>();
        int bestDistance = Integer.MAX_VALUE;
        for (Template template : all) {
            int distance = Math.abs(template.townHallLevel() - playerTownHallLevel);
            if (distance <= 2) {
                matching.add(template);
            }
            bestDistance = Math.min(bestDistance, distance);
        }
        if (matching.isEmpty()) {
            for (Template template : all) {
                if (Math.abs(template.townHallLevel() - playerTownHallLevel) == bestDistance) {
                    matching.add(template);
                }
            }
        }
        int index = random == null ? 0 : random.nextInt(matching.size());
        return matching.get(index);
    }
}
