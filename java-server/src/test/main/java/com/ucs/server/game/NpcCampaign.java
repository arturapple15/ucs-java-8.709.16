package com.ucs.server.game;

import com.ucs.server.data.GameData;
import com.ucs.server.data.GameData.NpcData;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads goblin campaign map JSON files from {@code /gamefiles/level/NPC/}.
 *
 * <p>Matches C# {@code ObjectManager.LoadNpcLevels}: level IDs start at {@code 17000000} and the
 * mission index is {@code levelId - 17000000}. The map file for each row comes from
 * {@code npcs.csv} ({@code LevelFile}), e.g. {@code level/npc1.json} ->
 * {@code /gamefiles/level/NPC/npc1.json}.</p>
 */
public final class NpcCampaign {

    public static final int NPC_LEVEL_ID_BASE = 17_000_000;
    private static final String LEVEL_BASE = "/gamefiles/level/NPC/";
    private static final Map<Integer, String> CACHE = new ConcurrentHashMap<>();

    private NpcCampaign() {
    }

    public static int indexForLevelId(int levelId) {
        if (levelId < NPC_LEVEL_ID_BASE) {
            return -1;
        }
        return levelId - NPC_LEVEL_ID_BASE;
    }

    public static int levelIdForIndex(int index) {
        return NPC_LEVEL_ID_BASE + index;
    }

    public static String levelJson(int index, GameData data) {
        if (index < 0 || data == null) {
            return null;
        }
        NpcData npc = data.npc(index);
        if (npc == null) {
            return null;
        }
        String cached = CACHE.get(index);
        if (cached != null) {
            return cached;
        }
        String fileName = fileName(npc, index);
        try (InputStream in = NpcCampaign.class.getResourceAsStream(LEVEL_BASE + fileName)) {
            if (in == null) {
                return null;
            }
            String json = new String(com.ucs.server.util.IoCompat.readAllBytes(in), StandardCharsets.UTF_8);
            CACHE.put(index, json);
            return json;
        } catch (IOException e) {
            return null;
        }
    }

    private static String fileName(NpcData npc, int index) {
        String levelFile = npc.levelFile() == null ? "" : npc.levelFile().replace('\\', '/');
        int slash = levelFile.lastIndexOf('/');
        String candidate = slash >= 0 ? levelFile.substring(slash + 1) : levelFile;
        if (!candidate.trim().isEmpty()) {
            return candidate;
        }
        if (index == 0) {
            return "tutorial_npc.json";
        }
        if (index == 1) {
            return "tutorial_npc2.json";
        }
        return "npc" + (index - 1) + ".json";
    }
}
