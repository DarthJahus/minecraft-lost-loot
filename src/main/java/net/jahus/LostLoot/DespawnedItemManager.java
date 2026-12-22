package net.jahus.LostLoot;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;


public class DespawnedItemManager {
    public static final Logger LOGGER = LoggerFactory.getLogger("LostLoot");
    private final List<ItemStack> despawnedItems = new ArrayList<>();
    private final List<String> despawnedItemsOwners = new ArrayList<>();
    private final List<Long> despawnedItemsTimes = new ArrayList<>();
    private final List<UUID> despawnedItemsUuids = new ArrayList<>();

    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Lost-loot save");
        t.setDaemon(true);
        return t;
    });

    private final Path dataFile;
    private final HolderLookup.Provider registries;

    public DespawnedItemManager(Path worldSavePath, HolderLookup.Provider registries) {
        this.dataFile = worldSavePath.resolve("LostLoot.dat");
        this.registries = registries;
        load();
    }

    public void addItem(ItemStack item, String nameString) {

        if (item == null || item.isEmpty()) {
            return;
        }
        if (!ItemFilter.allows(item)) {
            return;
        }

        int firstOccurrenceIndex = -1;
        int occurrences = 0;
        boolean replaced = false;

        for (int i = 0; i < despawnedItems.size(); i++) {
            if (despawnedItems.get(i).getItem() == item.getItem()) {
                if (firstOccurrenceIndex == -1) {
                    firstOccurrenceIndex = i;
                }
                occurrences++;
            }
        }

        if (LostLoot.itemLimit > 0 && occurrences >= LostLoot.itemLimit) {
            if (firstOccurrenceIndex != -1) {
                LOGGER.info("Item limit reached for {}. Replacing the oldest instance.", item.getItem().toString());
                despawnedItems.remove(firstOccurrenceIndex);
                despawnedItemsOwners.remove(firstOccurrenceIndex);
                despawnedItemsTimes.remove(firstOccurrenceIndex);
                despawnedItemsUuids.remove(firstOccurrenceIndex);
                replaced = true;
            }
        }

        if (!replaced) {
            if (itemLength() >= LostLoot.globalItemLimit && LostLoot.globalItemLimit > 0) {
                LOGGER.info("Met global item limit ({}). Removing oldest item to make room.", LostLoot.globalItemLimit);
                despawnedItems.removeFirst();
                despawnedItemsOwners.removeFirst();
                despawnedItemsTimes.removeFirst();
                despawnedItemsUuids.removeFirst();
            }
        }

        despawnedItems.add(item.copy());
        despawnedItemsOwners.add(nameString);
        despawnedItemsTimes.add(System.currentTimeMillis());
        despawnedItemsUuids.add(UUID.randomUUID());
    }

    /**
     * Deletes an item at a specified index with an option to save.
     * @param index id of the item to remove.
     * @param save whether to trigger a save operation after removal.
     * @return true if suppression succeeds; false otherwise.
     */
    public boolean removeAt(int index, boolean save) {
        if (index < 0 || index>=despawnedItems.size()) {
            return false;
        }
        despawnedItems.remove(index);
        despawnedItemsOwners.remove(index);
        despawnedItemsTimes.remove(index);
        despawnedItemsUuids.remove(index);

        if (save) saveAsync();
        return true;
    }

    /**
     * Deletes an item at a specified index. (Saves by default)
     * @param index id of the item to remove.
     * @return true if suppression succeeds; false otherwise.
     */
    public boolean removeAt(int index) {
        return removeAt(index, true);
    }

    /**
     * Empties the pool
     * @return count of removed items.
     */
    public int clear() {
        if (despawnedItems.isEmpty()) {
            return 0;
        }

        int count = despawnedItems.size();

        despawnedItems.clear();
        despawnedItemsOwners.clear();
        despawnedItemsTimes.clear();
        despawnedItemsUuids.clear();

        saveAsync();
        return count;
    }

    public synchronized itemData getAt(int index) {
        if (index < 0 || index >= despawnedItems.size()) return null;
        return new itemData(despawnedItems.get(index), despawnedItemsOwners.get(index), despawnedItemsTimes.get(index), despawnedItemsUuids.get(index));
    }

    public itemData getItem(RandomSource random) {
        int index = random.nextInt(despawnedItems.size());
        itemData data = new itemData(despawnedItems.remove(index), despawnedItemsOwners.remove(index), despawnedItemsTimes.remove(index), despawnedItemsUuids.remove(index));
        // Save now: the found item can be stored in a chunk that saves before the next autosave,
        // and a crash would then leave it in both places
        saveAsync();
        return data;
    }

    public int itemLength() {
        return despawnedItems.size();
    }

    /** Snapshot of the pool for /lostloot list */
    public java.util.List<itemData> snapshot() {
        java.util.List<itemData> out = new ArrayList<>(despawnedItems.size());
        for (int i = 0; i < despawnedItems.size(); i++) {
            out.add(new itemData(despawnedItems.get(i), despawnedItemsOwners.get(i), despawnedItemsTimes.get(i), despawnedItemsUuids.get(i)));
        }
        return out;
    }

    /** Zero-based index of the entry carrying this UUID, or -1 if none. */
    public int indexByUuid(UUID uuid) {
        for (int i = 0; i < despawnedItemsUuids.size(); i++) {
            if (despawnedItemsUuids.get(i).equals(uuid)) {
                return i;
            }
        }
        return -1;
    }

    /** Distinct non-blank owner names, deduplicated case-insensitively, in insertion order. */
    public List<String> distinctOwners() {
        List<String> out = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String owner : despawnedItemsOwners) {
            if (owner == null || owner.isBlank()) {
                continue;
            }
            if (seen.add(owner.toLowerCase(Locale.ROOT))) {
                out.add(owner);
            }
        }
        return out;
    }

    /**
     * Removes every entry matching the filter. Removals run descending so earlier
     * removals never shift the indices of the later ones. Saves once.
     * @return count of removed items.
     */
    public int clearIf(Predicate<itemData> filter) {
        List<Integer> toRemove = new ArrayList<>();
        for (int i = 0; i < despawnedItems.size(); i++) {
            itemData data = new itemData(despawnedItems.get(i), despawnedItemsOwners.get(i), despawnedItemsTimes.get(i), despawnedItemsUuids.get(i));
            if (filter.test(data)) {
                toRemove.add(i);
            }
        }
        toRemove.sort(Comparator.reverseOrder());
        for (int idx : toRemove) {
            despawnedItems.remove(idx);
            despawnedItemsOwners.remove(idx);
            despawnedItemsTimes.remove(idx);
            despawnedItemsUuids.remove(idx);
        }
        if (!toRemove.isEmpty()) {
            saveAsync();
        }
        return toRemove.size();
    }

    public void save() {
        CompoundTag compound = encode(despawnedItems, despawnedItemsOwners, despawnedItemsTimes, despawnedItemsUuids);
        try {
            WRITER.submit(() -> write(compound)).get();
        } catch (Exception e) {
            LOGGER.error(e.toString());
        }
    }

    // Copies the pool here and encodes on WRITER: encoding thousands of items on every find lagged the server thread.
    // Stack copies are cheap, and a later find can hand one of these stacks to a player while WRITER still encodes.
    public void saveAsync() {
        List<ItemStack> items = new ArrayList<>(despawnedItems.size());
        for (ItemStack stack : despawnedItems) items.add(stack.copy());
        List<String> owners = new ArrayList<>(despawnedItemsOwners);
        List<Long> times = new ArrayList<>(despawnedItemsTimes);
        List<UUID> uuids = new ArrayList<>(despawnedItemsUuids);
        WRITER.execute(() -> write(encode(items, owners, times, uuids)));
    }

    private CompoundTag encode(List<ItemStack> items, List<String> owners, List<Long> times, List<UUID> uuids) {
        CompoundTag compound = new CompoundTag();
        ListTag nbtList = new ListTag();
        ListTag nbtListOwners = new ListTag();
        ListTag nbtListTimes = new ListTag();
        ListTag nbtListUuids = new ListTag();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);

        for (int x = 0; x < items.size(); x++) {
            try {
                Tag encoded = ItemStack.CODEC.encodeStart(ops, items.get(x)).getOrThrow();
                nbtList.add(encoded);
                nbtListOwners.add(StringTag.valueOf(owners.get(x)));
                long[] tempArray = new long[1];
                tempArray[0] = times.get(x);
                nbtListTimes.add(new LongArrayTag(tempArray));
                nbtListUuids.add(StringTag.valueOf(uuids.get(x).toString()));
            } catch (Exception ignored) {
            }
        }

        compound.put("DespawnedItems", nbtList);
        compound.put("DespawnedOwners", nbtListOwners);
        compound.put("DespawnedTimes", nbtListTimes);
        compound.put("DespawnedUuids", nbtListUuids);
        return compound;
    }

    // Only ever runs on WRITER, so an older snapshot never lands after a newer one
    private void write(CompoundTag compound) {
        try {
            Path tmp = dataFile.resolveSibling(dataFile.getFileName() + ".tmp");
            NbtIo.writeCompressed(compound, tmp);
            Files.move(tmp, dataFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOGGER.error(e.toString());
        }
    }

    private void load() {
        if (!dataFile.toFile().exists()) {
            return;
        }

        try {
            CompoundTag compound = NbtIo.readCompressed(dataFile, NbtAccounter.unlimitedHeap());
            Optional<ListTag> nbtList = compound.getList("DespawnedItems");
            Optional<ListTag> nbtListOwners = compound.getList("DespawnedOwners");
            Optional<ListTag> nbtListTimes = compound.getList("DespawnedTimes");
            Optional<ListTag> nbtListUuids = compound.getList("DespawnedUuids");

            if (nbtList.isEmpty() || nbtListOwners.isEmpty() || nbtListTimes.isEmpty()) {
                return;
            }

            ListTag items = nbtList.get();
            ListTag owners = nbtListOwners.get();
            ListTag times = nbtListTimes.get();

            for (int i = 0; i < items.size(); i++) {
                try {
                    Optional<CompoundTag> optCompound = items.getCompound(i);
                    if (optCompound.isEmpty()) {
                        continue;
                    }
                    CompoundTag thisItem = optCompound.get();
                    DataResult<Pair<ItemStack, Tag>> item = ItemStack.CODEC.decode(registries.createSerializationContext(NbtOps.INSTANCE), thisItem);
                    ItemStack loadedStack = item.getOrThrow().getFirst();

                    // Names are never decoded from JSON: an anvil name like {"text":..} would get its formatting back
                    if (loadedStack.has(DataComponents.LORE)) {
                        ItemLore lore = loadedStack.get(DataComponents.LORE);
                        if (lore != null && !lore.lines().isEmpty()) {
                            List<Component> newLoreLines = new ArrayList<>();
                            for (Component line : lore.lines()) {
                                Component newLine = line;
                                if (line.getString().startsWith("{")) {
                                    try {
                                        JsonElement jsonElement = JsonParser.parseString(line.getString());
                                        DataResult<Pair<Component, JsonElement>> result = ComponentSerialization.CODEC.decode(registries.createSerializationContext(JsonOps.INSTANCE), jsonElement);
                                        newLine = result.getOrThrow().getFirst();
                                    } catch (Exception ignored) {
                                    }
                                }
                                newLoreLines.add(newLine);
                            }
                            loadedStack.set(DataComponents.LORE, new ItemLore(newLoreLines));
                        }
                    }

                    despawnedItems.add(loadedStack);
                    despawnedItemsOwners.add(owners.getStringOr(i, ""));
                    Optional<long[]> timeOpt = times.getLongArray(i);
                    if (timeOpt.isPresent() && timeOpt.get().length > 0) {
                        despawnedItemsTimes.add(timeOpt.get()[0]);
                    } else {
                        despawnedItemsTimes.add(0L);
                    }
                    // Older saves have no UUID list: mint fresh UUIDs, persisted on the next save.
                    String uuidRaw = nbtListUuids.isPresent() ? nbtListUuids.get().getStringOr(i, "") : "";
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(uuidRaw);
                    } catch (IllegalArgumentException e) {
                        uuid = UUID.randomUUID();
                    }
                    despawnedItemsUuids.add(uuid);
                } catch (Exception e) {
                    LostLoot.LOGGER.info("Skipping despawned item at index {} due to error: {}", i, e.getMessage());
                }
            }

        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static class itemData {
        public ItemStack item;
        public String owner;
        public long time;
        public UUID uuid;
        public String dateFormatted;
        public Component itemHoverName;

        itemData(ItemStack item, String owner, long time, UUID uuid) {
            this.item = item;
            this.owner = owner;
            this.time = time;
            this.uuid = uuid;
            LocalDateTime dateTime = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(time), ZoneId.systemDefault());
            this.dateFormatted = dateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
            this.itemHoverName = FindMessages.itemHoverName(this.item);
        }
    }
}
