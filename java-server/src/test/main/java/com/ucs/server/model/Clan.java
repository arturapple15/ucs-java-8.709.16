package com.ucs.server.model;

import com.ucs.server.json.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LAN clan (alliance) model. Persisted as {@code clans/<clanId>.json}.
 */
public final class Clan {

    public static final int ROLE_MEMBER = 1;
    public static final int ROLE_LEADER = 2;
    public static final int ROLE_ELDER = 3;
    public static final int ROLE_CO_LEADER = 4;
    public static final int MAX_MEMBERS = 50;
    public static final int MAX_CHAT_MESSAGES = 100;

    public static final int STREAM_TROOP_REQUEST = 1;
    public static final int STREAM_CHAT = 2;
    public static final int STREAM_INVITE = 3;
    public static final int STREAM_EVENT = 4;
    public static final int STREAM_CHALLENGE = 12;

    public static final int EVENT_JOIN = 3;
    public static final int EVENT_LEAVE = 4;
    public static final int EVENT_SETTINGS = 10;

    private long id;
    private String name;
    private String description;
    private int badgeId;
    private int type;
    private int requiredTrophies;
    private int warFrequency;
    private int origin;
    private int level = 1;
    private int exp;
    private int expInternal;
    private int warLogPublic;
    private int friendlyWar;
    private int wonWars;
    private int lostWars;
    private int drawWars;
    private final LinkedHashMap<Long, Member> members = new LinkedHashMap<>();
    private final List<ChatMessage> chatMessages = new ArrayList<>();

    public Clan(long id) {
        this.id = id;
        this.name = "Clan";
        this.description = "";
        this.origin = 32000001;
        this.level = 1;
    }

    private Clan() {
    }

    public long id() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String description() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public int badgeId() {
        return badgeId;
    }

    public void setBadgeId(int badgeId) {
        this.badgeId = badgeId;
    }

    public int type() {
        return type;
    }

    public void setType(int type) {
        this.type = type;
    }

    public int requiredTrophies() {
        return requiredTrophies;
    }

    public void setRequiredTrophies(int requiredTrophies) {
        this.requiredTrophies = requiredTrophies;
    }

    public int warFrequency() {
        return warFrequency;
    }

    public void setWarFrequency(int warFrequency) {
        this.warFrequency = warFrequency;
    }

    public int origin() {
        return origin;
    }

    public void setOrigin(int origin) {
        this.origin = origin;
    }

    public int level() {
        return level;
    }

    public void setLevel(int level) {
        this.level = Math.max(1, level);
    }

    public int exp() {
        return exp;
    }

    public void setExp(int exp) {
        this.exp = Math.max(0, exp);
    }

    public int expInternal() {
        return expInternal;
    }

    public void setExpInternal(int expInternal) {
        this.expInternal = Math.max(0, expInternal);
    }

    public int warLogPublic() {
        return warLogPublic;
    }

    public void setWarLogPublic(int warLogPublic) {
        this.warLogPublic = warLogPublic;
    }

    public int friendlyWar() {
        return friendlyWar;
    }

    public void setFriendlyWar(int friendlyWar) {
        this.friendlyWar = friendlyWar;
    }

    public int wonWars() {
        return wonWars;
    }

    public void setWonWars(int wonWars) {
        this.wonWars = wonWars;
    }

    public int lostWars() {
        return lostWars;
    }

    public void setLostWars(int lostWars) {
        this.lostWars = lostWars;
    }

    public int drawWars() {
        return drawWars;
    }

    public void setDrawWars(int drawWars) {
        this.drawWars = drawWars;
    }

    public synchronized List<Member> members() {
        return new ArrayList<>(members.values());
    }

    public synchronized Member member(long userId) {
        return members.get(userId);
    }

    public synchronized boolean hasMember(long userId) {
        return members.containsKey(userId);
    }

    public synchronized void addMember(Member member) {
        if (member == null) {
            return;
        }
        if (member.order() <= 0) {
            member.setOrder(members.size() + 1);
            member.setPreviousOrder(member.order());
        }
        members.put(member.userId(), member);
    }

    public synchronized Member removeMember(long userId) {
        return members.remove(userId);
    }

    public synchronized boolean isFull() {
        return members.size() >= MAX_MEMBERS;
    }

    public synchronized int memberCount() {
        return members.size();
    }

    public synchronized int totalTrophies() {
        int total = 0;
        for (Member member : members.values()) {
            total += member.trophies();
        }
        return total;
    }

    public synchronized List<ChatMessage> chatMessages() {
        return new ArrayList<>(chatMessages);
    }

    public synchronized void addChatMessage(ChatMessage message) {
        if (message == null) {
            return;
        }
        while (chatMessages.size() >= MAX_CHAT_MESSAGES) {
            chatMessages.remove(0);
        }
        chatMessages.add(message);
    }

    public synchronized ChatMessage findChatMessage(int messageId) {
        for (ChatMessage message : chatMessages) {
            if (message.id() == messageId) {
                return message;
            }
        }
        return null;
    }

    public synchronized ChatMessage removeChatMessage(int messageId) {
        for (int i = 0; i < chatMessages.size(); i++) {
            if (chatMessages.get(i).id() == messageId) {
                return chatMessages.remove(i);
            }
        }
        return null;
    }

    public synchronized void removeChatMessage(ChatMessage message) {
        if (message != null) {
            chatMessages.remove(message);
        }
    }

    public synchronized int nextChatMessageId() {
        int max = 0;
        for (ChatMessage message : chatMessages) {
            max = Math.max(max, message.id());
        }
        return max + 1;
    }

    public synchronized void addExperienceForDonation(int housingSpace) {
        expInternal += Math.max(0, housingSpace);
        exp = expInternal < 10 ? 1 : expInternal / 10;
        int oldLevel = level;
        switch (level) {
            case 1 -> { if (exp >= 500) level++; }
            case 2 -> { if (exp >= 1200) level++; }
            case 3 -> { if (exp >= 1900) level++; }
            case 4 -> { if (exp >= 3100) level++; }
            case 5 -> { if (exp >= 3800) level++; }
            case 6 -> { if (exp >= 4500) level++; }
            case 7 -> { if (exp >= 5200) level++; }
            case 8 -> { if (exp >= 5900) level++; }
            case 9 -> { if (exp >= 7900) level++; }
            case 10 -> { if (exp >= 8600) level++; }
            default -> {
                int xp = 700 * Math.max(1, level - 10);
                if (exp >= xp) {
                    level++;
                }
            }
        }
        if (oldLevel != level) {
            exp = 0;
            expInternal = 0;
        }
    }

    public Map<String, Object> toJsonMap() {
        Map<String, Object> root = new LinkedHashMap<>();
        synchronized (this) {
            root.put("id", id);
            root.put("name", name);
            root.put("description", description);
            root.put("badgeId", badgeId);
            root.put("type", type);
            root.put("requiredTrophies", requiredTrophies);
            root.put("warFrequency", warFrequency);
            root.put("origin", origin);
            root.put("level", level);
            root.put("exp", exp);
            root.put("expInternal", expInternal);
            root.put("warLogPublic", warLogPublic);
            root.put("friendlyWar", friendlyWar);
            root.put("wonWars", wonWars);
            root.put("lostWars", lostWars);
            root.put("drawWars", drawWars);
            List<Object> memberList = new ArrayList<>(members.size());
            for (Member member : members.values()) {
                memberList.add(member.toJsonMap());
            }
            root.put("members", memberList);
            List<Object> chatList = new ArrayList<>(chatMessages.size());
            for (ChatMessage message : chatMessages) {
                chatList.add(message.toJsonMap());
            }
            root.put("chatMessages", chatList);
        }
        return root;
    }

    public static Clan fromJsonMap(Map<String, Object> root) {
        Clan clan = new Clan();
        if (root == null) {
            return clan;
        }
        clan.id = Json.getLong(root, "id", Json.getLong(root, "alliance_id", 0L));
        clan.name = Json.getString(root, "name", Json.getString(root, "alliance_name", "Clan"));
        clan.description = Json.getString(root, "description", "");
        clan.badgeId = Json.getInt(root, "badgeId", Json.getInt(root, "alliance_badge", 0));
        clan.type = Json.getInt(root, "type", Json.getInt(root, "alliance_type", 0));
        clan.requiredTrophies = Json.getInt(root, "requiredTrophies",
                Json.getInt(root, "required_score", 0));
        clan.warFrequency = Json.getInt(root, "warFrequency", Json.getInt(root, "war_frequency", 0));
        clan.origin = Json.getInt(root, "origin", Json.getInt(root, "alliance_origin", 32000001));
        clan.level = Math.max(1, Json.getInt(root, "level", Json.getInt(root, "alliance_level", 1)));
        clan.exp = Json.getInt(root, "exp", Json.getInt(root, "alliance_experience", 0));
        clan.expInternal = Json.getInt(root, "expInternal",
                Json.getInt(root, "alliance_experience_internal", clan.exp));
        clan.warLogPublic = Json.getInt(root, "warLogPublic", Json.getInt(root, "war_log_public", 0));
        clan.friendlyWar = Json.getInt(root, "friendlyWar", Json.getInt(root, "friendly_war", 0));
        clan.wonWars = Json.getInt(root, "wonWars", Json.getInt(root, "won_wars", 0));
        clan.lostWars = Json.getInt(root, "lostWars", Json.getInt(root, "lost_wars", 0));
        clan.drawWars = Json.getInt(root, "drawWars", Json.getInt(root, "draw_wars", 0));
        List<Object> memberList = Json.getArray(root, "members");
        if (memberList != null) {
            for (Object element : memberList) {
                Map<String, Object> map = Json.asObject(element);
                if (map != null) {
                    Member member = Member.fromJsonMap(map);
                    if (member.userId() > 0) {
                        clan.members.put(member.userId(), member);
                    }
                }
            }
        }
        List<Object> chatList = Json.getArray(root, "chatMessages");
        if (chatList != null) {
            for (Object element : chatList) {
                Map<String, Object> map = Json.asObject(element);
                if (map != null) {
                    clan.chatMessages.add(ChatMessage.fromJsonMap(map));
                }
            }
        }
        return clan;
    }

    public static final class Member {
        private final long userId;
        private String name;
        private int role;
        private int avatarLevel;
        private int leagueId;
        private int trophies;
        private int donated;
        private int received;
        private int order;
        private int previousOrder;
        private long createdTime;
        private int warCooldown;
        private int warOptIn;

        public Member(long userId) {
            this.userId = userId;
            this.name = "Player";
            this.role = ROLE_MEMBER;
            this.avatarLevel = 1;
            this.order = 1;
            this.previousOrder = 1;
            this.createdTime = System.currentTimeMillis() / 1000L;
            this.warOptIn = 1;
        }

        public Member(long userId, String name, int role, int avatarLevel, int leagueId,
                      int trophies, int donated, int received, long createdTime) {
            this(userId);
            this.name = name == null ? "Player" : name;
            this.role = role;
            this.avatarLevel = avatarLevel;
            this.leagueId = leagueId;
            this.trophies = trophies;
            this.donated = donated;
            this.received = received;
            this.createdTime = createdTime > 0 ? createdTime : System.currentTimeMillis() / 1000L;
        }

        public long userId() {
            return userId;
        }

        public String name() {
            return name;
        }

        public void setName(String name) {
            this.name = name == null ? "Player" : name;
        }

        public int role() {
            return role;
        }

        public void setRole(int role) {
            this.role = role;
        }

        public int avatarLevel() {
            return avatarLevel;
        }

        public void setAvatarLevel(int avatarLevel) {
            this.avatarLevel = avatarLevel;
        }

        public int leagueId() {
            return leagueId;
        }

        public void setLeagueId(int leagueId) {
            this.leagueId = leagueId;
        }

        public int trophies() {
            return trophies;
        }

        public void setTrophies(int trophies) {
            this.trophies = trophies;
        }

        public int donated() {
            return donated;
        }

        public void setDonated(int donated) {
            this.donated = donated;
        }

        public int received() {
            return received;
        }

        public void setReceived(int received) {
            this.received = received;
        }

        public int order() {
            return order;
        }

        public void setOrder(int order) {
            this.order = order;
        }

        public int previousOrder() {
            return previousOrder;
        }

        public void setPreviousOrder(int previousOrder) {
            this.previousOrder = previousOrder;
        }

        public long createdTime() {
            return createdTime;
        }

        public void setCreatedTime(long createdTime) {
            this.createdTime = createdTime;
        }

        public int warCooldown() {
            return warCooldown;
        }

        public void setWarCooldown(int warCooldown) {
            this.warCooldown = warCooldown;
        }

        public int warOptIn() {
            return warOptIn;
        }

        public void setWarOptIn(int warOptIn) {
            this.warOptIn = warOptIn;
        }

        Map<String, Object> toJsonMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("userId", userId);
            map.put("name", name);
            map.put("role", role);
            map.put("avatarLevel", avatarLevel);
            map.put("leagueId", leagueId);
            map.put("trophies", trophies);
            map.put("donated", donated);
            map.put("received", received);
            map.put("order", order);
            map.put("previousOrder", previousOrder);
            map.put("createdTime", createdTime);
            map.put("warCooldown", warCooldown);
            map.put("warOptIn", warOptIn);
            return map;
        }

        static Member fromJsonMap(Map<String, Object> map) {
            long userId = Json.getLong(map, "userId", Json.getLong(map, "avatar_id", 0L));
            String name = Json.getString(map, "name", "Player");
            int role = Json.getInt(map, "role", ROLE_MEMBER);
            Member member = new Member(userId, name, role,
                    Json.getInt(map, "avatarLevel", 1),
                    Json.getInt(map, "leagueId", 0),
                    Json.getInt(map, "trophies", Json.getInt(map, "score", 0)),
                    Json.getInt(map, "donated", 0),
                    Json.getInt(map, "received", 0),
                    Json.getLong(map, "createdTime", System.currentTimeMillis() / 1000L));
            member.order = Json.getInt(map, "order", 1);
            member.previousOrder = Json.getInt(map, "previousOrder", member.order);
            member.warCooldown = Json.getInt(map, "warCooldown", 0);
            member.warOptIn = Json.getInt(map, "warOptIn", 1);
            return member;
        }
    }

    public static final class Donation {
        private final long donorId;
        private final int troopId;
        private int count;
        private final int level;

        public Donation(long donorId, int troopId, int count, int level) {
            this.donorId = donorId;
            this.troopId = troopId;
            this.count = count;
            this.level = level;
        }

        public long donorId() {
            return donorId;
        }

        public int troopId() {
            return troopId;
        }

        public int count() {
            return count;
        }

        public void addCount(int delta) {
            this.count += delta;
        }

        public int level() {
            return level;
        }

        Map<String, Object> toJsonMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("donorId", donorId);
            map.put("troopId", troopId);
            map.put("count", count);
            map.put("level", level);
            return map;
        }

        static Donation fromJsonMap(Map<String, Object> map) {
            return new Donation(
                    Json.getLong(map, "donorId", 0L),
                    Json.getInt(map, "troopId", 0),
                    Json.getInt(map, "count", 0),
                    Json.getInt(map, "level", 0));
        }
    }

    public static final class ChatMessage {
        private int type;
        private int id;
        private long senderId;
        private long homeId;
        private String senderName = "";
        private int senderLevel;
        private int senderLeagueId;
        private int senderRole;
        private long timestamp;
        private String message = "";
        private int eventType;
        private long avatarId;
        private String avatarName = "";
        private int maxTroop;
        private int maxSpell;
        private int donatedTroop;
        private int donatedSpell;
        private int layoutId;
        private List<Donation> unitDonations = new ArrayList<>();

        public ChatMessage(int type) {
            this.type = type;
            this.timestamp = System.currentTimeMillis() / 1000L;
        }

        public int type() { return type; }
        public void setType(int type) { this.type = type; }
        public int id() { return id; }
        public void setId(int id) { this.id = id; }
        public long senderId() { return senderId; }
        public void setSenderId(long senderId) { this.senderId = senderId; }
        public long homeId() { return homeId; }
        public void setHomeId(long homeId) { this.homeId = homeId; }
        public String senderName() { return senderName; }
        public void setSenderName(String senderName) { this.senderName = senderName == null ? "" : senderName; }
        public int senderLevel() { return senderLevel; }
        public void setSenderLevel(int senderLevel) { this.senderLevel = senderLevel; }
        public int senderLeagueId() { return senderLeagueId; }
        public void setSenderLeagueId(int senderLeagueId) { this.senderLeagueId = senderLeagueId; }
        public int senderRole() { return senderRole; }
        public void setSenderRole(int senderRole) { this.senderRole = senderRole; }
        public long timestamp() { return timestamp; }
        public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
        public String message() { return message; }
        public void setMessage(String message) { this.message = message == null ? "" : message; }
        public int eventType() { return eventType; }
        public void setEventType(int eventType) { this.eventType = eventType; }
        public long avatarId() { return avatarId; }
        public void setAvatarId(long avatarId) { this.avatarId = avatarId; }
        public String avatarName() { return avatarName; }
        public void setAvatarName(String avatarName) { this.avatarName = avatarName == null ? "" : avatarName; }
        public int maxTroop() { return maxTroop; }
        public void setMaxTroop(int maxTroop) { this.maxTroop = maxTroop; }
        public int maxSpell() { return maxSpell; }
        public void setMaxSpell(int maxSpell) { this.maxSpell = maxSpell; }
        public int donatedTroop() { return donatedTroop; }
        public void setDonatedTroop(int donatedTroop) { this.donatedTroop = donatedTroop; }
        public int donatedSpell() { return donatedSpell; }
        public void setDonatedSpell(int donatedSpell) { this.donatedSpell = donatedSpell; }
        public int layoutId() { return layoutId; }
        public void setLayoutId(int layoutId) { this.layoutId = layoutId; }
        public List<Donation> unitDonations() { return unitDonations; }
        public void setUnitDonations(List<Donation> unitDonations) {
            this.unitDonations = unitDonations == null ? new ArrayList<>() : unitDonations;
        }

        public int remainingCapacity() {
            return Math.max(0, maxTroop - donatedTroop);
        }

        public void addDonation(long donorId, int troopId, int count, int housingPerUnit, int level) {
            for (Donation donation : unitDonations) {
                if (donation.troopId() == troopId && donation.level() == level) {
                    donation.addCount(count);
                    donatedTroop += housingPerUnit * count;
                    return;
                }
            }
            unitDonations.add(new Donation(donorId, troopId, count, level));
            donatedTroop += housingPerUnit * count;
        }

        public int ageSeconds(long nowSeconds) {
            return (int) Math.max(0L, nowSeconds - timestamp);
        }

        Map<String, Object> toJsonMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", type);
            map.put("id", id);
            map.put("senderId", senderId);
            map.put("homeId", homeId);
            map.put("senderName", senderName);
            map.put("senderLevel", senderLevel);
            map.put("senderLeagueId", senderLeagueId);
            map.put("senderRole", senderRole);
            map.put("timestamp", timestamp);
            map.put("message", message);
            map.put("eventType", eventType);
            map.put("avatarId", avatarId);
            map.put("avatarName", avatarName);
            map.put("maxTroop", maxTroop);
            map.put("maxSpell", maxSpell);
            map.put("donatedTroop", donatedTroop);
            map.put("donatedSpell", donatedSpell);
            map.put("layoutId", layoutId);
            List<Object> donations = new ArrayList<>(unitDonations.size());
            for (Donation donation : unitDonations) {
                donations.add(donation.toJsonMap());
            }
            map.put("unitDonations", donations);
            return map;
        }

        static ChatMessage fromJsonMap(Map<String, Object> map) {
            ChatMessage m = new ChatMessage(Json.getInt(map, "type", STREAM_CHAT));
            m.id = Json.getInt(map, "id", 0);
            m.senderId = Json.getLong(map, "senderId", 0L);
            m.homeId = Json.getLong(map, "homeId", 0L);
            m.senderName = Json.getString(map, "senderName", "");
            m.senderLevel = Json.getInt(map, "senderLevel", 1);
            m.senderLeagueId = Json.getInt(map, "senderLeagueId", 0);
            m.senderRole = Json.getInt(map, "senderRole", 0);
            m.timestamp = Json.getLong(map, "timestamp", System.currentTimeMillis() / 1000L);
            m.message = Json.getString(map, "message", "");
            m.eventType = Json.getInt(map, "eventType", 0);
            m.avatarId = Json.getLong(map, "avatarId", 0L);
            m.avatarName = Json.getString(map, "avatarName", "");
            m.maxTroop = Json.getInt(map, "maxTroop", 0);
            m.maxSpell = Json.getInt(map, "maxSpell", 0);
            m.donatedTroop = Json.getInt(map, "donatedTroop", 0);
            m.donatedSpell = Json.getInt(map, "donatedSpell", 0);
            m.layoutId = Json.getInt(map, "layoutId", 0);
            List<Object> donations = Json.getArray(map, "unitDonations");
            if (donations != null) {
                for (Object element : donations) {
                    Map<String, Object> d = Json.asObject(element);
                    if (d != null) {
                        m.unitDonations.add(Donation.fromJsonMap(d));
                    }
                }
            }
            return m;
        }
    }
}
