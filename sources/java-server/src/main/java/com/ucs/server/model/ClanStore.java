package com.ucs.server.model;

import com.ucs.server.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Clan repository. In-memory when constructed with {@link #ClanStore()}; persistent when opened
 * with {@link #open(Path)} which loads {@code <clansDir>/<clanId>.json} on startup and writes
 * every change atomically.
 */
public final class ClanStore {

    private static final Logger LOG = LoggerFactory.getLogger(ClanStore.class);

    private final Path directory;
    private final ConcurrentHashMap<Long, Clan> clans = new ConcurrentHashMap<>();
    private final AtomicLong nextClanId = new AtomicLong(1);

    public ClanStore() {
        this.directory = null;
    }

    private ClanStore(Path directory) {
        this.directory = Objects.requireNonNull(directory, "directory");
    }

    public static ClanStore open(Path directory) {
        ClanStore store = new ClanStore(directory);
        store.loadExisting();
        return store;
    }

    public boolean isPersistent() {
        return directory != null;
    }

    public Path directory() {
        return directory;
    }

    public Path fileFor(long clanId) {
        return directory == null ? null : directory.resolve(Long.toString(clanId) + ".json");
    }

    private void loadExisting() {
        if (!Files.isDirectory(directory)) {
            return;
        }
        long max = 0;
        try (var stream = Files.list(directory)) {
            for (Path path : stream.filter(Files::isRegularFile).sorted().collect(java.util.stream.Collectors.toList())) {
                String fileName = path.getFileName().toString();
                if (!fileName.endsWith(".json")) {
                    continue;
                }
                try {
                    String text = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                    Clan clan = Clan.fromJsonMap(Json.parseObject(text));
                    if (clan.id() <= 0) {
                        String base = fileName.substring(0, fileName.length() - 5);
                        clan.setId(Long.parseLong(base));
                    }
                    clans.put(clan.id(), clan);
                    max = Math.max(max, clan.id());
                    LOG.info("Loaded clan {} '{}' ({} members) from {}", clan.id(), clan.name(),
                            clan.memberCount(), path.toAbsolutePath());
                } catch (IOException | RuntimeException e) {
                    LOG.warn("Skipping unreadable clan file {}: {}", path, e.getMessage());
                }
            }
        } catch (IOException e) {
            LOG.warn("Failed to scan clan directory {}: {}", directory, e.getMessage());
        }
        nextClanId.set(Math.max(1, max + 1));
    }

    public Optional<Clan> find(long clanId) {
        if (clanId <= 0) {
            return Optional.empty();
        }
        return Optional.ofNullable(clans.get(clanId));
    }

    public List<Clan> all() {
        List<Clan> list = new ArrayList<>(clans.values());
        list.sort(Comparator.comparingLong(Clan::id));
        return list;
    }

    public synchronized Clan create() {
        long id = nextClanId.getAndIncrement();
        while (clans.containsKey(id)) {
            id = nextClanId.getAndIncrement();
        }
        Clan clan = new Clan(id);
        clans.put(id, clan);
        return clan;
    }

    public synchronized void register(Clan clan) {
        if (clan == null || clan.id() <= 0) {
            return;
        }
        clans.put(clan.id(), clan);
        long current;
        do {
            current = nextClanId.get();
            if (clan.id() < current) {
                break;
            }
        } while (!nextClanId.compareAndSet(current, clan.id() + 1));
    }

    public void save(Clan clan) {
        if (clan == null) {
            return;
        }
        clans.putIfAbsent(clan.id(), clan);
        if (directory == null) {
            return;
        }
        try {
            writeAtomic(fileFor(clan.id()), Json.stringify(clan.toJsonMap()));
        } catch (IOException e) {
            LOG.error("Failed to save clan {} to {}", clan.id(), fileFor(clan.id()).toAbsolutePath(), e);
        }
    }

    public boolean delete(long clanId) {
        Clan removed = clans.remove(clanId);
        boolean deletedFile = false;
        if (directory != null) {
            try {
                deletedFile = Files.deleteIfExists(fileFor(clanId));
            } catch (IOException e) {
                LOG.error("Failed to delete clan file {}", fileFor(clanId).toAbsolutePath(), e);
            }
        }
        return removed != null || deletedFile;
    }

    public void saveAll() {
        if (directory == null) {
            return;
        }
        for (Clan clan : all()) {
            save(clan);
        }
    }

    private static void writeAtomic(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | UnsupportedOperationException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public Collection<Clan> snapshot() {
        return com.ucs.server.util.Compat.copyList(clans.values());
    }
}
