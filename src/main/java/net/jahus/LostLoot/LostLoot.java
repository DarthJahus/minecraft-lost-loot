package net.jahus.LostLoot;

import com.google.gson.*;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import net.jahus.LostLoot.DespawnedItemManager.itemData;


@Mod(LostLoot.MOD_ID)
public class LostLoot {
	public static final String MOD_ID = "lostloot";
	public static final Logger LOGGER = LoggerFactory.getLogger("LostLoot");
	public static DespawnedItemManager despawnedItemManager;
	private static final File CONFIG_FILE = new File("./config/lost-loot.json");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static boolean activeForFishing;
	public static boolean activeForBrushing;
	public static boolean onlyPlayerOwned;
	public static int itemLimit;
	public static int globalItemLimit;
	public static int fishingChance;
	public static int brushChance;
	public static int luckMultiplier;
	public static boolean globalBroadcast;
	private static List<ItemFilter.RawEntry> defaultFilterEntries() {
		List<ItemFilter.RawEntry> list = new ArrayList<>();
		// Plain ids/tags: any rarity
		list.add(ItemFilter.RawEntry.ofId("#minecraft:flowers"));
		list.add(ItemFilter.RawEntry.ofId("minecraft:dirt"));
		list.add(ItemFilter.RawEntry.ofId("minecraft:cobblestone"));
		list.add(ItemFilter.RawEntry.ofId("minecraft:kelp"));
		list.add(ItemFilter.RawEntry.ofId("minecraft:egg"));
		list.add(ItemFilter.RawEntry.ofId("minecraft:sand"));
		list.add(ItemFilter.RawEntry.ofId("minecraft:gravel"));
		// Example object entry: only common iron axes (document the format in default config)
		list.add(new ItemFilter.RawEntry("minecraft:iron_axe", List.of("common")));
		return list;
	}


	public LostLoot(IEventBus modBus) {
		loadOrCreateConfig();
		NeoForge.EVENT_BUS.register(this);
		LOGGER.info("LostLoot Started!");
	}

	@SubscribeEvent
	public void onServerStarting(ServerStartingEvent event) {
		onServerStart(event.getServer());
	}

	@SubscribeEvent
	public void onServerStopping(ServerStoppingEvent event) {
		onServerStop(event.getServer());
	}

	@SubscribeEvent
	public void onLevelSave(LevelEvent.Save event) {
		onServerSave();
	}

	@SubscribeEvent
	public void onRegisterCommands(RegisterCommandsEvent event) {
		var dispatcher = event.getDispatcher();
			dispatcher.register(
				Commands.literal("lostloot")

					.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))

						.then(Commands.literal("list")
							.executes(LostLoot::listPool)
						)

						.then(Commands.literal("delete")
							.then(Commands.argument("id_list", StringArgumentType.greedyString())
								.executes(context -> {
									String id_list = context.getArgument("id_list", String.class);
									return LostLoot.remItems(context, id_list);
								})
							)
						)

						.then(Commands.literal("clear")
							.executes(LostLoot::clearPool)
						)

						.then(Commands.literal("recover")
							.then(Commands.argument("id", IntegerArgumentType.integer())
								.executes(context -> {
									if (context.getSource().getPlayer() == null) {
										// should only happen with rcon and server command, maybe?
										context.getSource().sendFailure(Component.literal("Please, execute recover command as player."));
										return 0;
									}
									int id = context.getArgument("id", Integer.class);
									return LostLoot.recoverItem(context, id-1);
								})
							)
						)
			);
	}

	private void onServerStart(MinecraftServer server) {
		Path worldSavePath = server.getWorldPath(LevelResource.ROOT);
		despawnedItemManager = new DespawnedItemManager(worldSavePath, server.registryAccess());
		ItemFilter.invalidate();
	}

	private void onServerStop(MinecraftServer server) {
		if (despawnedItemManager != null) {
			despawnedItemManager.save();
		}
	}

	private void onServerSave() {
		if (despawnedItemManager != null) {
			despawnedItemManager.save();
		}
	}

	private void loadOrCreateConfig() {
		boolean needsUpdate = false;

		if (CONFIG_FILE.exists()) {
			try (FileReader reader = new FileReader(CONFIG_FILE)) {
				JsonObject json = GSON.fromJson(reader, JsonObject.class);

				if (json.has("activeForFishing")) {
					activeForFishing = json.get("activeForFishing").getAsBoolean();
				} else {
					activeForFishing = true;
					needsUpdate = true;
				}

				if (json.has("activeForBrushing")) {
					activeForBrushing = json.get("activeForBrushing").getAsBoolean();
				} else {
					activeForBrushing = true;
					needsUpdate = true;
				}

				if (json.has("onlyPlayerOwned")) {
					onlyPlayerOwned = json.get("onlyPlayerOwned").getAsBoolean();
				} else {
					onlyPlayerOwned = true;
					needsUpdate = true;
				}

				if (json.has("itemLimit")) {
					itemLimit = json.get("itemLimit").getAsInt();
				} else {
					itemLimit = 10;
					needsUpdate = true;
				}

				if (json.has("globalItemLimit")) {
					globalItemLimit = json.get("globalItemLimit").getAsInt();
				} else {
					globalItemLimit = 256;
					needsUpdate = true;
				}

				if (json.has("fishingChance")) {
					fishingChance = Math.max(1, json.get("fishingChance").getAsInt());
				} else {
					fishingChance = 100;
					needsUpdate = true;
				}

				if (json.has("brushChance")) {
					brushChance = Math.max(1, json.get("brushChance").getAsInt());
				} else {
					brushChance = 10;
					needsUpdate = true;
				}

				if (json.has("luckMultiplier")) {
					luckMultiplier = json.get("luckMultiplier").getAsInt();
				} else {
					luckMultiplier = 3;
					needsUpdate = true;
				}
				if (json.has("global_broadcast")) {
					globalBroadcast = json.get("global_broadcast").getAsBoolean();
				} else {
					globalBroadcast = false;
					needsUpdate = true;
				}

				// Global rarity allow-list (replaces min_rarity)
				List<String> globalRarityNames = new ArrayList<>();
				if (json.has("rarity") && json.get("rarity").isJsonArray()) {
					for (JsonElement el : json.getAsJsonArray("rarity")) {
						if (el.isJsonPrimitive()) globalRarityNames.add(el.getAsString());
					}
				} else if (json.has("min_rarity") && json.get("min_rarity").isJsonPrimitive()) {
					// Migrate old min_rarity floor to allow-list of that rarity and above
					String minRaw = json.get("min_rarity").getAsString();
					Rarity floor = ItemFilter.parseRarity(minRaw);
					if (floor != null) {
						for (Rarity r : Rarity.values()) {
							if (r.compareTo(floor) >= 0) {
								globalRarityNames.add(ItemFilter.rarityConfigName(r));
							}
						}
						LOGGER.info("Migrated min_rarity={} to rarity={}", minRaw, globalRarityNames);
					}
					needsUpdate = true;
				} else {
					needsUpdate = true;
				}

				String filterMode = "exclude";
				if (json.has("item_filter_mode")) {
					filterMode = json.get("item_filter_mode").getAsString();
				} else {
					needsUpdate = true;
				}

				List<ItemFilter.RawEntry> filterEntries = new ArrayList<>();
				if (json.has("item_filter") && json.get("item_filter").isJsonArray()) {
					for (JsonElement el : json.getAsJsonArray("item_filter")) {
						ItemFilter.RawEntry parsed = parseFilterEntry(el);
						if (parsed != null) filterEntries.add(parsed);
					}
				} else {
					filterEntries.addAll(defaultFilterEntries());
					needsUpdate = true;
				}

				ItemFilter.globalRarities = ItemFilter.parseRarityList(globalRarityNames);
				ItemFilter.mode = ItemFilter.Mode.parse(filterMode);
				ItemFilter.rawEntries = List.copyOf(filterEntries);
				ItemFilter.invalidate();

				if (needsUpdate) {
					saveConfig();
					LOGGER.info("Updated configuration file with missing values.");
				} else {
					LOGGER.info("Loaded configuration from file.");
				}
			} catch (IOException e) {
				LOGGER.error("Failed to read the configuration file.", e);
				createDefaultConfig();
			}
		} else {
			createDefaultConfig();
		}
	}

	private static ItemFilter.RawEntry parseFilterEntry(JsonElement el) {
		if (el == null || el.isJsonNull()) return null;
		if (el.isJsonPrimitive()) {
			String id = el.getAsString();
			return id == null || id.isBlank() ? null : ItemFilter.RawEntry.ofId(id);
		}
		if (el.isJsonObject()) {
			JsonObject obj = el.getAsJsonObject();
			if (!obj.has("id") || !obj.get("id").isJsonPrimitive()) {
				LOGGER.warn("item_filter object without string id: {}", el);
				return null;
			}
			String id = obj.get("id").getAsString();
			List<String> rarities = new ArrayList<>();
			if (obj.has("rarity") && obj.get("rarity").isJsonArray()) {
				for (JsonElement r : obj.getAsJsonArray("rarity")) {
					if (r.isJsonPrimitive()) rarities.add(r.getAsString());
				}
			}
			return new ItemFilter.RawEntry(id, rarities);
		}
		LOGGER.warn("Unsupported item_filter entry: {}", el);
		return null;
	}

	public static MutableComponent suggestedCommand(String text, String command, ChatFormatting color) {
		return Component.literal(text)
			.withStyle(
			style -> style
				.withClickEvent(new ClickEvent.SuggestCommand(command))
				.withColor(color)
				.withHoverEvent(
					new HoverEvent.ShowText(
						Component.literal("Auto-type command:\n")
							.append(
									Component.literal(command).withStyle(s -> s.withColor(color))
							)
					)
				)
			);
	}

	public static MutableComponent suggestedCommand(String command, ChatFormatting color) {
		return suggestedCommand(command, command, color);
	}

	private void saveConfig() {
		JsonObject json = new JsonObject();
		json.addProperty("activeForFishing", activeForFishing);
		json.addProperty("activeForBrushing", activeForBrushing);
		json.addProperty("onlyPlayerOwned", onlyPlayerOwned);
		json.addProperty("itemLimit", itemLimit);
		json.addProperty("globalItemLimit", globalItemLimit);
		json.addProperty("fishingChance", fishingChance);
		json.addProperty("brushChance", brushChance);
		json.addProperty("luckMultiplier", luckMultiplier);
		json.addProperty("global_broadcast", globalBroadcast);

		JsonArray rarityArr = new JsonArray();
		for (Rarity r : ItemFilter.globalRarities) {
			rarityArr.add(ItemFilter.rarityConfigName(r));
		}
		json.add("rarity", rarityArr);

		json.addProperty("item_filter_mode", ItemFilter.mode.configName());
		JsonArray filterArr = new JsonArray();
		for (ItemFilter.RawEntry entry : ItemFilter.rawEntries) {
			if (entry.rarityNames.isEmpty()) {
				filterArr.add(entry.id);
			} else {
				JsonObject obj = new JsonObject();
				obj.addProperty("id", entry.id);
				JsonArray rr = new JsonArray();
				for (String name : entry.rarityNames) rr.add(name);
				obj.add("rarity", rr);
				filterArr.add(obj);
			}
		}
		json.add("item_filter", filterArr);

		CONFIG_FILE.getParentFile().mkdirs();

		try (FileWriter writer = new FileWriter(CONFIG_FILE)) {
			GSON.toJson(json, writer);
		} catch (IOException e) {
			LOGGER.error("Failed to write the configuration file.", e);
		}
	}

	private void createDefaultConfig() {
		activeForFishing = true;
		activeForBrushing = true;
		onlyPlayerOwned = true;
		itemLimit = 10;
		globalItemLimit = 256;
		fishingChance = 100;
		brushChance = 10;
		luckMultiplier = 3;
		globalBroadcast = false;
		ItemFilter.globalRarities = Set.of();
		ItemFilter.mode = ItemFilter.Mode.EXCLUDE;
		ItemFilter.rawEntries = defaultFilterEntries();

		saveConfig();
		LOGGER.info("Created default configuration file.");
	}

	private static int recoverItem(CommandContext<CommandSourceStack> ctx, int id) {
		CommandSourceStack source = ctx.getSource();

		if (despawnedItemManager == null) {
			source.sendFailure(Component.literal("Pool not loaded yet."));
			return 0;
		}

		if (id < 0 || id >= despawnedItemManager.itemLength()) {
			source.sendFailure(
				Component.literal("Invalid item id: %d. Use ".formatted(id+1))
					.append(suggestedCommand("/lostloot list", ChatFormatting.GOLD))
					.append(Component.literal(" to see valid identifiers."))
			);
			return 0;
		}

		ServerPlayer player = source.getPlayer();
		assert player != null;  // checked in dispatcher, assertion to sooth IntelliJ

		itemData item = despawnedItemManager.getAt(id);
		if (item == null) {
			source.sendFailure(
					Component.literal("Invalid item at id %d. Use ".formatted(id+1))
							.append(suggestedCommand("/lostloot list", ChatFormatting.GOLD))
							.append(Component.literal(" to see valid identifiers."))
			);
			return 0;
		}

		boolean bGiven;
		int slotId = player.getInventory().getFreeSlot();

		if (slotId == -1) {
			// No free slot ;
			// could drop with player.drop(item.item.copy(), false, Prediction.PREDICTED);
			bGiven = false;
		} else {
			// Free slot, insert.
			// Can use add(item.item), but we already got the slot, so why not?
			bGiven = player.getInventory().add(slotId, item.item.copy());
		}

		if (bGiven) {
			if (!despawnedItemManager.removeAt(id)) {
				// the item has already been given, but the admin has to know that the deletion has failed
				source.sendSuccess(() -> Component.literal("Failed to delete the given item (id %02d).".formatted(id+1)).withStyle(ChatFormatting.GRAY), false);
			}

			MutableComponent msg = Component.literal("").withStyle(ChatFormatting.GREEN);
			msg.append(Component.literal("Gave item ["));
			msg.append(Component.literal("%02d".formatted(id+1)).withStyle(ChatFormatting.AQUA));
			msg.append(Component.literal("] "));
			msg.append(item.itemHoverName);
			msg.append(Component.literal(" (lost by "));
			msg.append(Component.literal(item.owner.isBlank() ? "unknown" : item.owner).withStyle(ChatFormatting.YELLOW));
			msg.append(Component.literal(" on "));
			msg.append(Component.literal(item.dateFormatted).withStyle(ChatFormatting.LIGHT_PURPLE));
			msg.append(Component.literal(") to "));
			msg.append(Component.literal(player.getPlainTextName()).withStyle(ChatFormatting.GOLD));
			msg.append(Component.literal(" from lost items pool."));

			source.sendSuccess(() -> msg, true);
			return Command.SINGLE_SUCCESS;
		} else {
			MutableComponent msg = Component.literal("");  // .withStyle(ChatFormatting.RED);
			msg.append(Component.literal("Failed to give item ["));
			msg.append(Component.literal("%02d".formatted(id+1)).withStyle(ChatFormatting.AQUA));
			msg.append(Component.literal("] "));
			msg.append(item.itemHoverName);
			msg.append(Component.literal(" (lost by "));
			msg.append(Component.literal(item.owner.isBlank() ? "unknown" : item.owner).withStyle(ChatFormatting.YELLOW));
			msg.append(Component.literal(" on "));
			msg.append(Component.literal(item.dateFormatted).withStyle(ChatFormatting.LIGHT_PURPLE));
			msg.append(Component.literal(") to "));
			msg.append(Component.literal(player.getPlainTextName()).withStyle(ChatFormatting.GOLD));
			msg.append(Component.literal(". Free a slot up in the inventory."));

			source.sendFailure(msg);
			return 0;
		}
	}

	private static int remItem(CommandContext<CommandSourceStack> ctx, int id) {
		CommandSourceStack source = ctx.getSource();

		if (despawnedItemManager == null) {
			source.sendFailure(Component.literal("Pool not loaded yet."));
			return 0;
		}

		if (id < 0 || id >= despawnedItemManager.itemLength()) {
			source.sendFailure(
				Component.literal("Invalid item id: %d. Use ".formatted(id+1))
					.append(suggestedCommand("/lostloot list", ChatFormatting.GOLD))
					.append(Component.literal(" to see valid identifiers."))
			);
			return 0;
		}

		if (despawnedItemManager.removeAt(id)) {
			source.sendSuccess(() -> Component.literal("Removed item [%d] from the lost loot pool.".formatted(id+1)).withStyle(ChatFormatting.GREEN), true);
			return Command.SINGLE_SUCCESS;
		} else {
			source.sendFailure(Component.literal("Failed to remove item with id %d".formatted(id+1)).withStyle(ChatFormatting.RED));
			return 0;
		}

	}

	private static int remItems(CommandContext<CommandSourceStack> ctx, String raw) {
		CommandSourceStack source = ctx.getSource();

		if (despawnedItemManager == null) {
			source.sendFailure(Component.literal("Pool not loaded yet."));
			return 0;
		}

		String[] parts = raw.split(",");
		List<Integer> id_list = new ArrayList<>(); // 1-based, as typed by the operator
		List<String> invalid = new ArrayList<>();

		for (String part : parts) {
			String token = part.strip();
			if (token.isEmpty()) continue;
			try {
				int n = Integer.parseInt(token);
				if (n <= 0) {
					invalid.add(token);
				} else {
					id_list.add(n);
				}
			} catch (NumberFormatException e) {
				invalid.add(token);
			}
		}

		if (!invalid.isEmpty()) {
			source.sendFailure(Component.literal(
					"Invalid identifier%s: %s. Use positive integers only.".formatted(
							invalid.size() == 1 ? "" : "s",
							String.join(", ", invalid)
					)
			).withStyle(ChatFormatting.RED));
			return 0;
		}

		if (id_list.isEmpty()) {
			source.sendFailure(Component.literal("No valid id provided. Example: /lostloot delete 1,4,5")
					.withStyle(ChatFormatting.RED));
			return 0;
		}

		// Unique + sort descending (1-based) so removals don't shift lower indices
		id_list = id_list.stream().distinct().sorted(Comparator.reverseOrder()).toList();

		int removed = 0;
		List<Integer> notFound = new ArrayList<>();

		for (int oneBased : id_list) {
			// ToDo: Consider condition where another admin changes the list during this loop

			int zeroBased = oneBased - 1;

			if (zeroBased < 0 || zeroBased >= despawnedItemManager.itemLength()) {
				notFound.add(oneBased);
				continue;
			}

			if (despawnedItemManager.removeAt(zeroBased, false)) {
				removed++;
			} else {
				notFound.add(oneBased);
			}
		}

		if (removed > 0) {
			despawnedItemManager.saveAsync();
		}

		final String removedMsg = "Removed %d item%s from the lost loot pool.".formatted(removed, removed == 1 ? "" : "s");
		if (removed > 0) {
			source.sendSuccess(() -> Component.literal(removedMsg).withStyle(ChatFormatting.GREEN), true);
		}
		if (!notFound.isEmpty()) {
			source.sendFailure(Component.literal(
					"Could not remove identifier%s: %s. Use ".formatted(
							notFound.size() == 1 ? "" : "s",
							notFound.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "))
					)
				).withStyle(ChatFormatting.RED)
					.append(suggestedCommand("/lostloot list", ChatFormatting.GOLD))
					.append(" to see valid identifiers.").withStyle(ChatFormatting.RED)
			);
		}

		return removed > 0 ? Command.SINGLE_SUCCESS : 0;
	}

	private static int clearPool(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();

		if (despawnedItemManager == null) {
			source.sendFailure(Component.literal("Pool not loaded yet."));
			return 0;
		}

		int removedCount = despawnedItemManager.clear();
		if (removedCount > 0) {
			source.sendSuccess(() -> Component.literal("Correctly emptied %d items from the pool.".formatted(removedCount)).withStyle(ChatFormatting.GREEN), true);
        } else {
			source.sendSuccess(() -> Component.literal("The pool was already empty.").withStyle(ChatFormatting.GRAY), false);
        }
        return Command.SINGLE_SUCCESS;
    }

	// ToDo: paginate / chunk when the pool is huge (hundreds/thousands of entries)
	//  to avoid flooding the client with too many chat messages in one go.

	private static int listPool(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		if (despawnedItemManager == null) {
			source.sendFailure(Component.literal("Pool not loaded yet."));
			return 0;
		}
		List<DespawnedItemManager.itemData> pool = despawnedItemManager.snapshot();
		if (pool.isEmpty()) {
			source.sendSuccess(() -> Component.literal("Lost loot pool is empty.")
					.withStyle(ChatFormatting.GRAY), false);
			return Command.SINGLE_SUCCESS;
		}

		source.sendSuccess(() -> Component.literal("Lost loot pool (%d):".formatted(pool.size()))
				.withStyle(ChatFormatting.GOLD), false);

		for (int i = 0; i < pool.size(); i++) {
			DespawnedItemManager.itemData data = pool.get(i);
			final int oneBased = i + 1;

			MutableComponent line = Component.literal("");

			// [id]
			line.append(Component.literal("[%02d] ".formatted(oneBased)).withStyle(ChatFormatting.GOLD));

			// rec: green, suggest recover element
			line.append(suggestedCommand("♻", "/lostloot recover %d".formatted(oneBased), ChatFormatting.GREEN));

			// del: red, suggest delete element
			line.append(suggestedCommand("🗑", "/lostloot delete %d".formatted(oneBased), ChatFormatting.RED));

			line.append(Component.literal(" "));

			line.append(FindMessages.listEntry(data.item, data.owner, data.time));

			source.sendSuccess(() -> line, false);
		}
		return Command.SINGLE_SUCCESS;
	}
}
