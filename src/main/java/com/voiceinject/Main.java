package com.voiceinject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Client entrypoint for voiceinject.
 *
 * Pipeline:
 *   keybind (hold or tap) -> microphone capture -> speech-to-text -> chatbox
 */
public final class Main implements ClientModInitializer {
	public static final String MOD_ID = "voiceinject";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static Config config;
	/** Direct message conversations; memory only unless the player chooses to save history. */
	static final DirectMessages dms = new DirectMessages();
	/** The DM system is switched off for now; its code stays so it can come back by flipping this. */
	static final boolean DMS_ENABLED = false;
	private static VoiceController controller;

	@Override
	public void onInitializeClient() {
		config = Config.load();
		Keybinds.register();

		controller = new VoiceController(
				config,
				new MicrophoneCapture(config),
				new SpeechToText(config),
				new ChatInjector(config)
		);

		ClientTickEvents.END_CLIENT_TICK.register(controller::tick);
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			controller.microphone.close();
			if (DMS_ENABLED && config.dmSaveHistory) DmHistory.save();
		});
		if (DMS_ENABLED) {
			if (config.dmSaveHistory) DmHistory.load();
			ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, time) -> {
				dms.remember(message.getString());
				boolean incoming = params.chatType().is(ChatType.MSG_COMMAND_INCOMING);
				if (!incoming && !params.chatType().is(ChatType.MSG_COMMAND_OUTGOING)) return;
				// Vanilla /msg: the chat type says it is a DM, so no pattern is needed.
				String player = incoming ? (sender != null ? sender.name() : params.name().getString())
						: params.targetName().map(Component::getString).orElse(null);
				String text = signed != null ? signed.decoratedContent().getString() : message.getString();
				if (player != null) controller.onDirectMessage(player, incoming, text);
			});
			ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
				if (overlay) return;
				String line = message.getString();
				dms.remember(line);
				// Only system messages are matched against formats; player chat could otherwise imitate a DM.
				DirectMessages.Parsed parsed = DirectMessages.parse(line, config.dmFormats);
				if (parsed != null) controller.onDirectMessage(parsed.player(), parsed.incoming(), parsed.message());
			});
			HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "direct_messages"),
					(graphics, delta) -> controller.renderDirectMessages(graphics, Minecraft.getInstance()));
		}
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "recording"), (graphics, delta) -> {
			Minecraft client = Minecraft.getInstance();
			if (client.player != null && controller.microphone.isRecording() && !client.gui.hud.isHidden()) {
				// A small microphone silhouette, drawn without a texture dependency.
				graphics.fill(8, 8, 20, 26, 0xAA000000);
				graphics.fill(12, 10, 16, 18, 0xFFFF4545);
				graphics.fill(10, 15, 11, 20, 0xFFFFFFFF);
				graphics.fill(17, 15, 18, 20, 0xFFFFFFFF);
				graphics.fill(11, 20, 17, 21, 0xFFFFFFFF);
				graphics.fill(13, 21, 15, 24, 0xFFFFFFFF);
				graphics.fill(11, 24, 17, 25, 0xFFFFFFFF);
				// Audio recorded while the model loads is kept and decoded once it is ready.
				graphics.text(client.font, Component.translatable(controller.speechToText.loaded()
						? "voiceinject.recording" : "voiceinject.recording.loading"), 24, 13, 0xFFFFFFFF);
				// In Hold mode the release sends straight to this command, so it must be visible before then.
				String command = controller.selectedCommand();
				if (!command.isEmpty()) graphics.text(client.font, client.font.plainSubstrByWidth(Component.translatable("voiceinject.hot.selected",
						HotCommands.display(command)).getString(), graphics.guiWidth() - 16), 8, 30, 0xFFFFFF80);
			}
		});
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "preview"),
				(graphics, delta) -> controller.renderPreview(graphics, Minecraft.getInstance()));
		LOGGER.info("Initialized (mode={})", config.mode);
	}

	/** When the DM panel shows: for a few seconds after a message, always, or never. */
	public enum DmPanel { AUTO, ALWAYS, OFF }
	/** What speech may send: anything, nothing as plain open chat, or only voice macros. */
	public enum SpeechOutput { ALL, NO_OPEN_CHAT, MACROS_ONLY }

	public enum RecordingMode {
		/** Hold to record, release to transcribe and send. */
		HOLD,
		/** Tap to record, tap to preview, then tap to send the selected alternative. */
		TAP
	}

	/** Settings saved in the instance config directory. */
	public static final class Config {
		public RecordingMode mode = RecordingMode.HOLD;
		public SpeechModel speechModel = SpeechModel.LGRAPH;
		/** Off: no recording, no model download or memory; hot commands still work. */
		public boolean speechEnabled = true;
		/** Named sets of hot commands; never empty. */
		public List<Profile> profiles = List.of(new Profile("Default", List.of()));
		public int profile;
		public String microphoneSource = "@DEFAULT_SOURCE@";
		/** Patterns that find DMs in server messages; vanilla /msg needs none. */
		public List<DirectMessages.Format> dmFormats = DirectMessages.DEFAULT_FORMATS;
		/** How a DM reply is sent; {player} is the conversation, {text} the reply. */
		public String dmReplyCommand = "/msg {player} {text}";
		/** Keep DM history between sessions in voiceinject-dms.json instead of only until leaving the world. */
		public boolean dmSaveHistory;
		public DmPanel dmPanel = DmPanel.AUTO;
		/** Spoken phrase to the command it runs when a recording is exactly that phrase. */
		public Map<String, String> macros = Map.of();
		public SpeechOutput speechOutput = SpeechOutput.ALL;
		/** Spoken phrase to the text that replaces it in recognized speech, such as a name to a username. */
		public Map<String, String> replacements = Map.of();
		static boolean validMacro(String command) { return !command.isEmpty() && !command.contains("\n") && HotCommands.valid(command); }
		static boolean validReplacement(String text) { return !text.isBlank() && !text.contains("\n"); }

		/** A named set of hot commands. */
		public record Profile(String name, List<String> commands) {}
		/** Pause before each chained command after the first, in ticks, picked at random in this range. */
		public int delayMinTicks = HotCommands.DEFAULT_MIN_SPACING_TICKS, delayMaxTicks = HotCommands.DEFAULT_MAX_SPACING_TICKS;
		static final int NAME_LENGTH = 32;

		/** The hot commands of the active profile. */
		public List<String> hotCommands() { return profiles.get(profile).commands(); }

		/** Phrase-to-value pairs from a JSON object, skipping any with a blank phrase or an invalid value. */
		private static Map<String, String> shortcuts(JsonObject saved, String key, java.util.function.Predicate<String> validValue) {
			if (!saved.has(key) || !saved.get(key).isJsonObject()) return Map.of();
			Map<String, String> result = new java.util.LinkedHashMap<>();
			for (var entry : saved.getAsJsonObject(key).entrySet()) {
				String phrase = VoiceShortcuts.normalize(entry.getKey());
				if (!entry.getValue().isJsonPrimitive() || phrase.isEmpty()) continue;
				String value = entry.getValue().getAsString().trim();
				if (validValue.test(value)) result.put(phrase, value);
			}
			return java.util.Collections.unmodifiableMap(result);
		}

		/** Valid, non-blank commands from a JSON array, at most {@link HotCommands#LIMIT}. */
		private static List<String> commands(JsonElement array) {
			List<String> commands = new ArrayList<>();
			if (array == null || !array.isJsonArray()) return commands;
			for (JsonElement entry : array.getAsJsonArray()) {
				if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) continue;
				String value = entry.getAsString().trim();
				if (!value.isEmpty() && HotCommands.valid(value) && commands.size() < HotCommands.LIMIT) commands.add(value);
			}
			return List.copyOf(commands);
		}

		/** A reply command is one valid command naming {player}. */
		static boolean validReply(String reply) {
			return reply.contains("{player}") && HotCommands.valid(reply) && HotCommands.split(reply).size() == 1;
		}

		static String profileName(String name, int index) {
			String trimmed = name == null ? "" : name.trim();
			return trimmed.isEmpty() ? "Profile " + (index + 1) : trimmed.substring(0, Math.min(NAME_LENGTH, trimmed.length()));
		}
		private static Path path() {
			return FabricLoader.getInstance().getConfigDir().resolve("voiceinject.json");
		}
		public static Config load() {
			Config result = new Config();
			if (Files.exists(path())) {
				try {
					JsonObject saved = JsonParser.parseString(Files.readString(path())).getAsJsonObject();
					result.mode = enumOr(saved, "mode", RecordingMode.class, result.mode);
					result.speechOutput = enumOr(saved, "speechOutput", SpeechOutput.class, result.speechOutput);
					result.speechModel = enumOr(saved, "speechModel", SpeechModel.class, result.speechModel);
					if (saved.has("microphoneSource") && saved.get("microphoneSource").isJsonPrimitive()) {
						result.microphoneSource = saved.get("microphoneSource").getAsString();
					}
					if (saved.has("speechEnabled") && saved.get("speechEnabled").isJsonPrimitive()) {
						result.speechEnabled = saved.get("speechEnabled").getAsBoolean();
					}
					List<Profile> profiles = new ArrayList<>();
					if (saved.has("profiles") && saved.get("profiles").isJsonArray()) {
						for (JsonElement entry : saved.getAsJsonArray("profiles")) {
							if (!entry.isJsonObject()) continue;
							JsonObject object = entry.getAsJsonObject();
							JsonElement name = object.get("name");
							profiles.add(new Profile(profileName(name != null && name.isJsonPrimitive() ? name.getAsString() : "", profiles.size()),
									commands(object.get("commands"))));
						}
					} else {
						// Settings from before profiles: their hot commands become the first profile.
						profiles.add(new Profile("Default", commands(saved.get("hotCommands"))));
					}
					if (!profiles.isEmpty()) result.profiles = List.copyOf(profiles);
					if (saved.has("delayMinTicks") && saved.has("delayMaxTicks")) {
						result.delayMinTicks = Math.clamp(saved.get("delayMinTicks").getAsInt(), HotCommands.MIN_SPACING_LIMIT, HotCommands.MAX_SPACING_LIMIT);
						result.delayMaxTicks = Math.clamp(saved.get("delayMaxTicks").getAsInt(), result.delayMinTicks, HotCommands.MAX_SPACING_LIMIT);
					}
					if (saved.has("dmFormats") && saved.get("dmFormats").isJsonArray()) {
						List<DirectMessages.Format> formats = new ArrayList<>();
						for (JsonElement entry : saved.getAsJsonArray("dmFormats")) {
							if (!entry.isJsonObject() || !entry.getAsJsonObject().has("pattern")) continue;
							JsonObject object = entry.getAsJsonObject();
							DirectMessages.Format format = DirectMessages.Format.of(object.get("pattern").getAsString(),
									!object.has("incoming") || object.get("incoming").getAsBoolean());
							if (format != null) formats.add(format);
						}
						result.dmFormats = List.copyOf(formats);
					}
					if (saved.has("dmReplyCommand") && saved.get("dmReplyCommand").isJsonPrimitive()) {
						String reply = saved.get("dmReplyCommand").getAsString().trim();
						if (validReply(reply)) result.dmReplyCommand = reply;
					}
					result.macros = shortcuts(saved, "macros", Config::validMacro);
					result.replacements = shortcuts(saved, "replacements", Config::validReplacement);
					if (saved.has("dmSaveHistory") && saved.get("dmSaveHistory").isJsonPrimitive()) result.dmSaveHistory = saved.get("dmSaveHistory").getAsBoolean();
					result.dmPanel = enumOr(saved, "dmPanel", DmPanel.class, result.dmPanel);
					if (saved.has("profile") && saved.get("profile").isJsonPrimitive()) {
						result.profile = Math.clamp(saved.get("profile").getAsInt(), 0, result.profiles.size() - 1);
					}
				} catch (Exception e) {
					// The next save overwrites the file, so keep the unreadable one for the player to recover.
					LOGGER.warn("Could not load voice settings; using defaults and keeping a copy in voiceinject.json.bak", e);
					try { Files.copy(path(), path().resolveSibling("voiceinject.json.bak"), StandardCopyOption.REPLACE_EXISTING); }
					catch (IOException copy) { LOGGER.warn("Could not back up voice settings", copy); }
				}
			}
			return result;
		}
		/** One bad or outdated value falls back to its default instead of discarding the rest of the file. */
		private static <E extends Enum<E>> E enumOr(JsonObject saved, String key, Class<E> type, E fallback) {
			JsonElement value = saved.get(key);
			if (value == null || !value.isJsonPrimitive()) return fallback;
			try { return Enum.valueOf(type, value.getAsString()); }
			catch (IllegalArgumentException e) { LOGGER.warn("Ignoring unknown {} '{}' in voice settings", key, value.getAsString()); return fallback; }
		}
		public boolean save() {
			try {
				Files.createDirectories(path().getParent());
				Path temporary = Files.createTempFile(path().getParent(), "voiceinject-settings", ".tmp");
				try {
					JsonObject saved = new JsonObject();
					saved.addProperty("mode", mode.name());
					saved.addProperty("speechOutput", speechOutput.name());
					saved.addProperty("speechModel", speechModel.name());
					saved.addProperty("microphoneSource", microphoneSource);
					saved.addProperty("speechEnabled", speechEnabled);
					JsonArray profilesJson = new JsonArray();
					for (Profile each : profiles) {
						JsonObject object = new JsonObject();
						object.addProperty("name", each.name());
						JsonArray commands = new JsonArray();
						each.commands().forEach(commands::add);
						object.add("commands", commands);
						profilesJson.add(object);
					}
					saved.add("profiles", profilesJson);
					saved.addProperty("profile", profile);
					saved.addProperty("delayMinTicks", delayMinTicks);
					saved.addProperty("delayMaxTicks", delayMaxTicks);
					JsonArray formats = new JsonArray();
					for (DirectMessages.Format format : dmFormats) {
						JsonObject object = new JsonObject();
						object.addProperty("pattern", format.pattern());
						object.addProperty("incoming", format.incoming());
						formats.add(object);
					}
					saved.add("dmFormats", formats);
					saved.addProperty("dmReplyCommand", dmReplyCommand);
					saved.addProperty("dmSaveHistory", dmSaveHistory);
					saved.addProperty("dmPanel", dmPanel.name());
					JsonObject macrosJson = new JsonObject();
					macros.forEach(macrosJson::addProperty);
					saved.add("macros", macrosJson);
					JsonObject replacementsJson = new JsonObject();
					replacements.forEach(replacementsJson::addProperty);
					saved.add("replacements", replacementsJson);
					Files.writeString(temporary, new GsonBuilder().setPrettyPrinting().create().toJson(saved) + "\n");
					Files.move(temporary, path(), StandardCopyOption.REPLACE_EXISTING);
				} finally { Files.deleteIfExists(temporary); }
				return true;
			} catch (IOException e) { LOGGER.error("Could not save voice settings", e); return false; }
		}
	}

	/** Saves and loads DM history in voiceinject-dms.json, only when the player has chosen to keep it. */
	static final class DmHistory {
		private static Path path() {
			return FabricLoader.getInstance().getConfigDir().resolve("voiceinject-dms.json");
		}
		static void load() {
			if (!Files.exists(path())) return;
			try {
				JsonArray saved = JsonParser.parseString(Files.readString(path())).getAsJsonArray();
				for (JsonElement entry : saved) {
					JsonObject object = entry.getAsJsonObject();
					DirectMessages.Conversation conversation = dms.restore(object.get("player").getAsString());
					conversation.muted = object.has("muted") && object.get("muted").getAsBoolean();
					for (JsonElement each : object.getAsJsonArray("messages")) {
						JsonObject message = each.getAsJsonObject();
						conversation.messages.addLast(new DirectMessages.Message(message.get("incoming").getAsBoolean(),
								message.get("text").getAsString(), message.get("time").getAsLong()));
						conversation.lastActivity = Math.max(conversation.lastActivity, message.get("time").getAsLong());
					}
				}
			} catch (Exception e) {
				LOGGER.warn("Could not load saved direct messages", e);
			}
		}
		static void save() {
			JsonArray saved = new JsonArray();
			for (DirectMessages.Conversation conversation : dms.recent()) {
				JsonObject object = new JsonObject();
				object.addProperty("player", conversation.player);
				object.addProperty("muted", conversation.muted);
				JsonArray messages = new JsonArray();
				for (DirectMessages.Message message : conversation.messages) {
					JsonObject each = new JsonObject();
					each.addProperty("incoming", message.incoming());
					each.addProperty("text", message.text());
					each.addProperty("time", message.time());
					messages.add(each);
				}
				object.add("messages", messages);
				saved.add(object);
			}
			try {
				Path temporary = Files.createTempFile(path().getParent(), "voiceinject-dms", ".tmp");
				try {
					Files.writeString(temporary, saved.toString());
					Files.move(temporary, path(), StandardCopyOption.REPLACE_EXISTING);
				} finally { Files.deleteIfExists(temporary); }
			} catch (IOException e) {
				LOGGER.warn("Could not save direct messages", e);
			}
		}
		static void delete() {
			try { Files.deleteIfExists(path()); }
			catch (IOException e) { LOGGER.warn("Could not delete saved direct messages", e); }
		}
	}

	public static final class ConfigScreen extends Screen {
		private final Screen parent;
		private final Config settings;
		private boolean saveFailed;
		/** Listed once per visit: init() runs again on every resize and on return from Key Binds or Hot commands. */
		private final List<String> sources = MicrophoneCapture.availableSources();
		ConfigScreen(Screen parent, Config settings) {
			super(Component.translatable("voiceinject.settings"));
			this.parent = parent;
			this.settings = settings;
		}
		private Component modeLabel() {
			return Component.translatable("voiceinject.mode", Component.translatable("voiceinject.mode." + settings.mode.name().toLowerCase(java.util.Locale.ROOT)));
		}
		private Component microphoneLabel() {
			String source = settings.microphoneSource.equals("@DEFAULT_SOURCE@")
					? Component.translatable("voiceinject.microphone.default").getString()
					: settings.microphoneSource;
			if (source.length() > 44) source = source.substring(0, 41) + "...";
			return Component.translatable("voiceinject.microphone", source);
		}
		private Component speechLabel() {
			return CommonComponents.optionStatus(Component.translatable("voiceinject.speech"), settings.speechEnabled);
		}
		private Component modelLabel() {
			return Component.translatable("voiceinject.model", modelName(settings.speechModel));
		}
		/** Whether the selected model is installed, downloading (with progress), unpacking or failed; read every frame. */
		private Component modelStatus() {
			if (!settings.speechEnabled) return Component.translatable("voiceinject.speech.off").withColor(0xFFAAAAAA);
			SpeechModel selected = settings.speechModel;
			SpeechToText.Progress progress = controller.speechToText.progress(selected);
			if (progress != null) {
				if (progress.unpacking()) return Component.translatable("voiceinject.model.status.unpacking").withColor(0xFFFFFF80);
				return (progress.total() > 0
						? Component.translatable("voiceinject.model.status.progress", progress.received() * 100 / progress.total(),
								progress.received() / 1_000_000, progress.total() / 1_000_000)
						: Component.translatable("voiceinject.model.status.received", progress.received() / 1_000_000)).withColor(0xFFFFFF80);
			}
			if (controller.speechToText.failed(selected)) return Component.translatable("voiceinject.model.status.failed").withColor(0xFFFF5555);
			return controller.speechToText.installed(selected)
					? Component.translatable("voiceinject.model.status.installed").withColor(0xFF80FF80)
					: Component.translatable("voiceinject.model.status.missing").withColor(0xFFAAAAAA);
		}
		@Override protected void init() {
			addRenderableWidget(Button.builder(modeLabel(), button -> {
				settings.mode = settings.mode == RecordingMode.HOLD ? RecordingMode.TAP : RecordingMode.HOLD;
				saveFailed = !settings.save();
				button.setMessage(modeLabel());
			}).bounds(width / 2 - 100, height / 2 - 100, 98, 20).build());
			addRenderableWidget(Button.builder(speechLabel(), button -> {
				settings.speechEnabled = !settings.speechEnabled;
				if (!settings.speechEnabled) controller.speechToText.unload();
				saveFailed = !settings.save();
				button.setMessage(speechLabel());
			}).bounds(width / 2 + 2, height / 2 - 100, 98, 20).build());
			addRenderableWidget(Button.builder(modelLabel(), button -> {
				// No download here: the consent screen asks when settings close or recording starts.
				settings.speechModel = settings.speechModel.next();
				saveFailed = !settings.save();
				button.setMessage(modelLabel());
			}).bounds(width / 2 - 100, height / 2 - 76, 200, 20).build());
			addRenderableWidget(Button.builder(microphoneLabel(), button -> {
				int current = sources.indexOf(settings.microphoneSource);
				settings.microphoneSource = sources.get((current + 1) % sources.size());
				saveFailed = !settings.save();
				button.setMessage(microphoneLabel());
			}).bounds(width / 2 - 100, height / 2 - 6, 200, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.keybinds"), button ->
					minecraft.gui.setScreen(new KeyBindsScreen(this, minecraft.options)))
					.bounds(width / 2 - 100, height / 2 + 18, 98, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.hot.title"), button ->
					minecraft.gui.setScreen(new HotCommandScreen(this, settings)))
					.bounds(width / 2 + 2, height / 2 + 18, 98, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.macros.title"), button ->
					minecraft.gui.setScreen(new ShortcutScreen(this, settings, true)))
					.bounds(width / 2 - 100, height / 2 + 42, 98, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.replacements.title"), button ->
					minecraft.gui.setScreen(new ShortcutScreen(this, settings, false)))
					.bounds(width / 2 + 2, height / 2 + 42, 98, 20).build());
			if (DMS_ENABLED) addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.title"), button ->
					minecraft.gui.setScreen(new DmScreen(this, settings)))
					.bounds(width / 2 - 100, height / 2 + 66, 200, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
					.bounds(width / 2 - 100, height / 2 + 82 + dmRow(), 200, 20).build());
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			graphics.centeredText(font, title, width / 2, height / 2 - 116, 0xFFFFFFFF);
			SpeechModel selected = settings.speechModel;
			graphics.centeredText(font, Component.translatable("voiceinject.model.sizes", selected.downloadSize(), selected.installedSize(), selected.memorySize()),
					width / 2, height / 2 - 52, 0xFFCCCCCC);
			// The model's strengths and costs, so players can choose before anything downloads.
			String key = "voiceinject.model." + selected.name().toLowerCase(java.util.Locale.ROOT);
			graphics.centeredText(font, Component.translatable(key + ".pros"), width / 2, height / 2 - 41, 0xFF80FF80);
			graphics.centeredText(font, Component.translatable(key + ".cons"), width / 2, height / 2 - 30, 0xFFFF9090);
			graphics.centeredText(font, modelStatus(), width / 2, height / 2 - 19, 0xFFFFFFFF);
			graphics.centeredText(font, Component.translatable("voiceinject.settings.help"), width / 2, height / 2 + 66 + dmRow(), 0xFFCCCCCC);
			if (saveFailed) graphics.centeredText(font, Component.translatable("voiceinject.settings.save_failed"), width / 2, height / 2 + 106 + dmRow(), 0xFFFF5555);
		}
		/** Extra height for the Direct messages row, which only shows while DMs are enabled. */
		private static int dmRow() { return DMS_ENABLED ? 24 : 0; }
		@Override public void onClose() {
			// After Okay the player returns here to watch the download; No leaves settings.
			if (controller.offerDownload(minecraft, this, parent)) return;
			minecraft.gui.setScreen(parent);
			// A newly chosen model loads now, not on the next recording.
			if (minecraft.player != null) controller.speechToText.preload();
		}
		@Override public boolean isPauseScreen() { return false; }
	}

	/** Asks before a speech model is downloaded for the first time. */
	public static final class ModelConsentScreen extends Screen {
		private final Screen accepted, declined;
		private final SpeechModel model;
		private final SpeechToText speechToText;
		ModelConsentScreen(Screen accepted, Screen declined, SpeechModel model, SpeechToText speechToText) {
			super(Component.translatable("voiceinject.consent.title"));
			this.accepted = accepted;
			this.declined = declined;
			this.model = model;
			this.speechToText = speechToText;
		}
		@Override protected void init() {
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.consent.okay"), button -> answer(true))
					.bounds(width / 2 - 104, height / 2 + 30, 100, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.consent.no"), button -> answer(false))
					.bounds(width / 2 + 4, height / 2 + 30, 100, 20).build());
		}
		private void answer(boolean consent) {
			if (consent) speechToText.prepare(model);
			Screen next = consent ? accepted : declined;
			minecraft.gui.setScreen(next);
			if (next == null && minecraft.player != null) {
				VoiceController.showStatus(minecraft, consent
						? Component.translatable("voiceinject.model_downloading", modelName(model), model.downloadSize())
						: Component.translatable("voiceinject.consent.declined"));
			}
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			String key = "voiceinject.model." + model.name().toLowerCase(java.util.Locale.ROOT);
			graphics.centeredText(font, title, width / 2, height / 2 - 66, 0xFFFFFFFF);
			graphics.centeredText(font, Component.translatable("voiceinject.consent.size", modelName(model), model.downloadSize(), model.installedSize(), model.memorySize()),
					width / 2, height / 2 - 44, 0xFFFFFFFF);
			graphics.centeredText(font, Component.translatable(key + ".pros"), width / 2, height / 2 - 26, 0xFF80FF80);
			graphics.centeredText(font, Component.translatable(key + ".cons"), width / 2, height / 2 - 14, 0xFFFF9090);
			graphics.centeredText(font, Component.translatable("voiceinject.consent.source"), width / 2, height / 2 + 6, 0xFFCCCCCC);
		}
		/** Escape counts as No. */
		@Override public void onClose() { answer(false); }
		@Override public boolean isPauseScreen() { return false; }
	}

	static Component modelName(SpeechModel model) {
		return Component.translatable("voiceinject.model." + model.name().toLowerCase(java.util.Locale.ROOT));
	}

	public static final class HotCommandScreen extends Screen {
		private final Screen parent;
		private final Config settings;
		/** Every profile's name and slots, edited together: Save keeps all of them, Cancel none. */
		private final List<String> names = new ArrayList<>();
		private final List<List<String>> drafts = new ArrayList<>();
		/** The profile shown, which becomes the active one on Save. */
		private int current;
		private int delayMin, delayMax;
		private DelaySlider minSlider, maxSlider;
		private Component error = Component.empty();
		HotCommandScreen(Screen parent, Config settings) {
			super(Component.translatable("voiceinject.hot.title"));
			this.parent = parent;
			this.settings = settings;
			for (Config.Profile profile : settings.profiles) addProfile(profile.name(), profile.commands());
			current = settings.profile;
			delayMin = settings.delayMinTicks;
			delayMax = settings.delayMaxTicks;
		}
		private void addProfile(String name, List<String> commands) {
			List<String> slots = new ArrayList<>();
			for (int i = 0; i < HotCommands.LIMIT; i++) slots.add(i < commands.size() ? commands.get(i) : "");
			names.add(name);
			drafts.add(slots);
		}
		private int top() { return Math.max(46, height / 2 - 96); }

		/** Picks a delay in ticks, shown in seconds; the two sliders keep min at or below max. */
		private final class DelaySlider extends AbstractSliderButton {
			private final boolean isMin;
			DelaySlider(int x, int y, int width, boolean isMin) {
				super(x, y, width, 20, Component.empty(), toValue(isMin ? delayMin : delayMax));
				this.isMin = isMin;
				updateMessage();
			}
			private static double toValue(int ticks) {
				return (ticks - HotCommands.MIN_SPACING_LIMIT) / (double) (HotCommands.MAX_SPACING_LIMIT - HotCommands.MIN_SPACING_LIMIT);
			}
			private int ticks() {
				return HotCommands.MIN_SPACING_LIMIT + (int) Math.round(value * (HotCommands.MAX_SPACING_LIMIT - HotCommands.MIN_SPACING_LIMIT));
			}
			@Override protected void updateMessage() {
				setMessage(Component.translatable(isMin ? "voiceinject.delay.min" : "voiceinject.delay.max",
						String.format(java.util.Locale.ROOT, "%.2f", ticks() / 20.0)));
			}
			@Override protected void applyValue() {
				if (isMin) delayMin = ticks(); else delayMax = ticks();
				DelaySlider other = isMin ? maxSlider : minSlider;
				if (delayMin > delayMax && other != null) {
					if (isMin) delayMax = delayMin; else delayMin = delayMax;
					other.setValue(toValue(isMin ? delayMax : delayMin));
				}
			}
		}
		@Override protected void init() {
			int fieldWidth = Math.min(360, width - 32);
			int left = (width - fieldWidth) / 2;
			int top = top();
			int wide = fieldWidth * 3 / 10, narrow = (fieldWidth - 2 * wide - 12) / 2;
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.profile", current + 1, names.size()), button -> {
				current = (current + 1) % names.size();
				rebuildWidgets();
			}).bounds(left, top, wide, 20).build());
			EditBox name = new EditBox(font, left + wide + 4, top, wide, 20, Component.translatable("voiceinject.profile.name"));
			name.setMaxLength(Config.NAME_LENGTH);
			name.setValue(names.get(current));
			name.setResponder(value -> names.set(current, value));
			addRenderableWidget(name);
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.profile.new"), button -> {
				addProfile(Config.profileName("", names.size()), List.of());
				current = names.size() - 1;
				rebuildWidgets();
			}).bounds(left + 2 * wide + 8, top, narrow, 20).build());
			Button delete = addRenderableWidget(Button.builder(Component.translatable("voiceinject.profile.delete"), button -> {
				names.remove(current);
				drafts.remove(current);
				current = Math.min(current, names.size() - 1);
				rebuildWidgets();
			}).bounds(left + 2 * wide + narrow + 12, top, narrow, 20)
					.tooltip(Tooltip.create(Component.translatable("voiceinject.profile.delete.tooltip"))).build());
			delete.active = names.size() > 1;
			for (int i = 0; i < HotCommands.LIMIT; i++) {
				final int slot = i;
				String draft = drafts.get(current).get(i);
				Component label = draft.isBlank()
						? Component.translatable("voiceinject.hot.empty", i + 1)
						: Component.literal(font.plainSubstrByWidth(HotCommands.display(draft), fieldWidth - 16));
				addRenderableWidget(Button.builder(label, button -> minecraft.gui.setScreen(new HotCommandEditScreen(slot)))
						.bounds(left, top + 24 + i * 22, fieldWidth, 20).build());
			}
			minSlider = addRenderableWidget(new DelaySlider(left, top + 136, fieldWidth / 2 - 2, true));
			maxSlider = addRenderableWidget(new DelaySlider(left + fieldWidth / 2 + 2, top + 136, fieldWidth / 2 - 2, false));
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.hot.save"), button -> {
				List<Config.Profile> profiles = new ArrayList<>();
				for (int i = 0; i < names.size(); i++) {
					List<String> values = drafts.get(i).stream().map(String::trim).filter(value -> !value.isEmpty()).toList();
					if (values.stream().anyMatch(value -> !HotCommands.valid(value))) {
						error = Component.translatable("voiceinject.hot.invalid");
						return;
					}
					profiles.add(new Config.Profile(Config.profileName(names.get(i), i), values));
				}
				List<Config.Profile> previous = settings.profiles;
				int previousProfile = settings.profile, previousMin = settings.delayMinTicks, previousMax = settings.delayMaxTicks;
				settings.profiles = List.copyOf(profiles);
				settings.profile = current;
				settings.delayMinTicks = delayMin;
				settings.delayMaxTicks = Math.max(delayMin, delayMax);
				if (settings.save()) onClose();
				else {
					settings.profiles = previous;
					settings.profile = previousProfile;
					settings.delayMinTicks = previousMin;
					settings.delayMaxTicks = previousMax;
					error = Component.translatable("voiceinject.settings.save_failed");
				}
			}).bounds(width / 2 - 104, top + 160, 100, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
					.bounds(width / 2 + 4, top + 160, 100, 20).build());
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			graphics.centeredText(font, title, width / 2, 8, 0xFFFFFFFF);
			graphics.centeredText(font, Component.translatable("voiceinject.hot.help"), width / 2, 22, 0xFFCCCCCC);
			graphics.centeredText(font, Component.translatable("voiceinject.hot.lines"), width / 2, 34, 0xFFCCCCCC);
			if (!error.getString().isEmpty()) graphics.centeredText(font, error, width / 2, top() + 184, 0xFFFF5555);
			else if (delayMin < HotCommands.SAFE_SPACING_TICKS) graphics.centeredText(font, Component.translatable("voiceinject.delay.warning"), width / 2, top() + 184, 0xFFFFFF55);
		}
		@Override public void onClose() { minecraft.gui.setScreen(parent); }
		@Override public boolean isPauseScreen() { return false; }

		/** Edits one slot in a multi-line box: each line is one command. Done keeps the edit; Cancel or Escape drops it. */
		final class HotCommandEditScreen extends Screen {
			private final int slot;
			private String draft;
			private Component error = Component.empty();
			HotCommandEditScreen(int slot) {
				super(Component.translatable("voiceinject.hot.slot", slot + 1));
				this.slot = slot;
				this.draft = drafts.get(current).get(slot);
			}
			@Override protected void init() {
				int fieldWidth = Math.min(360, width - 32);
				int boxHeight = Math.min(100, Math.max(40, height - 130));
				int top = 52;
				MultiLineEditBox box = MultiLineEditBox.builder()
						.setX((width - fieldWidth) / 2)
						.setY(top)
						.setPlaceholder(Component.literal("/home\n/msg PlayerName {text}"))
						.build(font, fieldWidth, boxHeight, title);
				box.setCharacterLimit(HotCommands.MAX_LENGTH);
				box.setValue(draft);
				box.setValueListener(value -> draft = value);
				addRenderableWidget(box);
				setInitialFocus(box);
				addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> {
					if (!HotCommands.valid(draft.trim())) {
						error = Component.translatable("voiceinject.hot.invalid");
						return;
					}
					drafts.get(current).set(slot, draft.trim());
					onClose();
				}).bounds(width / 2 - 104, top + boxHeight + 8, 100, 20).build());
				addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
						.bounds(width / 2 + 4, top + boxHeight + 8, 100, 20).build());
			}
			@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
				super.extractRenderState(graphics, mouseX, mouseY, partialTick);
				graphics.centeredText(font, title, width / 2, 8, 0xFFFFFFFF);
				graphics.centeredText(font, Component.translatable("voiceinject.hot.help"), width / 2, 22, 0xFFCCCCCC);
				graphics.centeredText(font, Component.translatable("voiceinject.hot.lines"), width / 2, 34, 0xFFCCCCCC);
				graphics.centeredText(font, error, width / 2, 52 + Math.min(100, Math.max(40, height - 130)) + 34, 0xFFFF5555);
			}
			@Override public void onClose() { minecraft.gui.setScreen(HotCommandScreen.this); }
			@Override public boolean isPauseScreen() { return false; }
		}
	}

	/** Edits voice macros or replacements as "phrase = value" lines in one box. */
	public static final class ShortcutScreen extends Screen {
		private final Screen parent;
		private final Config settings;
		private final boolean macros;
		private String draft;
		private SpeechOutput output;
		private Component error = Component.empty();
		ShortcutScreen(Screen parent, Config settings, boolean macros) {
			super(Component.translatable(macros ? "voiceinject.macros.title" : "voiceinject.replacements.title"));
			this.parent = parent;
			this.settings = settings;
			this.macros = macros;
			this.draft = VoiceShortcuts.format(macros ? settings.macros : settings.replacements);
			this.output = settings.speechOutput;
		}
		private String outputKey() { return "voiceinject.output." + output.name().toLowerCase(java.util.Locale.ROOT); }
		/** Below the box: the Speech sends row on the macros screen, then Save and Cancel. */
		private int buttonsY() { return 52 + boxHeight() + 8 + (macros ? 24 : 0); }
		private int boxHeight() { return Math.min(120, Math.max(40, height - 154)); }
		@Override protected void init() {
			int fieldWidth = Math.min(360, width - 32);
			MultiLineEditBox box = MultiLineEditBox.builder()
					.setX((width - fieldWidth) / 2)
					.setY(52)
					.setPlaceholder(Component.literal(macros ? "home = /home\ngo to spawn = /spawn" : "alex = Alex_123\nsam = xX_Sam_Xx"))
					.build(font, fieldWidth, boxHeight(), title);
			box.setCharacterLimit(4000);
			box.setValue(draft);
			box.setValueListener(value -> draft = value);
			addRenderableWidget(box);
			setInitialFocus(box);
			if (macros) addRenderableWidget(Button.builder(Component.translatable("voiceinject.output", Component.translatable(outputKey())), button -> {
				output = SpeechOutput.values()[(output.ordinal() + 1) % SpeechOutput.values().length];
				rebuildWidgets();
			}).bounds(width / 2 - 104, 52 + boxHeight() + 8, 208, 20).tooltip(Tooltip.create(Component.translatable(outputKey() + ".tooltip"))).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.hot.save"), button -> {
				int bad = VoiceShortcuts.badLine(draft, macros ? Config::validMacro : Config::validReplacement);
				if (bad > 0) {
					error = Component.translatable(macros ? "voiceinject.macros.invalid" : "voiceinject.replacements.invalid", bad);
					return;
				}
				Map<String, String> previous = macros ? settings.macros : settings.replacements;
				SpeechOutput previousOutput = settings.speechOutput;
				Map<String, String> parsed = java.util.Collections.unmodifiableMap(VoiceShortcuts.parse(draft));
				if (macros) { settings.macros = parsed; settings.speechOutput = output; } else settings.replacements = parsed;
				if (settings.save()) onClose();
				else {
					if (macros) settings.macros = previous; else settings.replacements = previous;
					settings.speechOutput = previousOutput;
					error = Component.translatable("voiceinject.settings.save_failed");
				}
			}).bounds(width / 2 - 104, buttonsY(), 100, 20).build());
			addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
					.bounds(width / 2 + 4, buttonsY(), 100, 20).build());
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			graphics.centeredText(font, title, width / 2, 8, 0xFFFFFFFF);
			String help = macros ? "voiceinject.macros.help" : "voiceinject.replacements.help";
			graphics.centeredText(font, Component.translatable(help), width / 2, 22, 0xFFCCCCCC);
			graphics.centeredText(font, Component.translatable(help + ".2"), width / 2, 34, 0xFFCCCCCC);
			graphics.centeredText(font, error, width / 2, buttonsY() + 26, 0xFFFF5555);
		}
		@Override public void onClose() { minecraft.gui.setScreen(parent); }
		@Override public boolean isPauseScreen() { return false; }
	}

	/** Every conversation: list on the left, history on the right, a reply box below. */
	public static final class DmScreen extends Screen {
		private final Screen parent;
		private final Config settings;
		private String selected;
		private String draft = "";
		/** Lines scrolled up from the newest message. */
		private int scroll;
		private EditBox reply;
		DmScreen(Screen parent, Config settings) {
			super(Component.translatable("voiceinject.dm.title"));
			this.parent = parent;
			this.settings = settings;
			if (controller.dmTarget != null && dms.get(controller.dmTarget) != null) selected = controller.dmTarget;
		}
		private DirectMessages.Conversation conversation() {
			DirectMessages.Conversation found = dms.get(selected);
			if (found == null && !dms.recent().isEmpty()) {
				found = dms.recent().get(0);
				selected = found.player;
			}
			return found;
		}
		@Override protected void init() {
			DirectMessages.Conversation current = conversation();
			if (current != null) current.unread = 0;
			int y = 28;
			for (DirectMessages.Conversation each : dms.recent()) {
				if (y > height - 84) break;
				Button button = addRenderableWidget(Button.builder(Component.literal(font.plainSubstrByWidth(
						each.player + (each.unread > 0 ? " (" + each.unread + ")" : ""), 92)), b -> {
					selected = each.player;
					scroll = 0;
					rebuildWidgets();
				}).bounds(8, y, 100, 20).build());
				button.active = each != current;
				y += 22;
			}
			int panelRight = width - 8;
			reply = new EditBox(font, 116, height - 52, panelRight - 116 - 54, 20, Component.translatable("voiceinject.dm.reply"));
			reply.setMaxLength(HotCommands.COMMAND_LENGTH);
			reply.setValue(draft);
			reply.setResponder(value -> draft = value);
			reply.setHint(Component.translatable("voiceinject.dm.reply.hint"));
			reply.active = current != null;
			addRenderableWidget(reply);
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.send"), b -> send()).bounds(panelRight - 50, height - 52, 50, 20).build()).active = current != null;
			int rowWidth = 96 + 60 + 60 + 70 + 60 + 16, x = (width - rowWidth) / 2;
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.voice"), b -> {
				controller.replyTo(current.player);
				onClose();
			}).bounds(x, height - 26, 96, 20).tooltip(Tooltip.create(Component.translatable("voiceinject.dm.voice.tooltip"))).build()).active = current != null;
			addRenderableWidget(Button.builder(Component.translatable(current != null && current.muted ? "voiceinject.dm.unmute" : "voiceinject.dm.mute"), b -> {
				current.muted = !current.muted;
				rebuildWidgets();
			}).bounds(x + 100, height - 26, 60, 20).tooltip(Tooltip.create(Component.translatable("voiceinject.dm.mute.tooltip"))).build()).active = current != null;
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.close"), b -> {
				dms.remove(current.player);
				if (current.player.equalsIgnoreCase(controller.dmTarget)) controller.replyTo(null);
				selected = null;
				rebuildWidgets();
			}).bounds(x + 164, height - 26, 60, 20).tooltip(Tooltip.create(Component.translatable("voiceinject.dm.close.tooltip"))).build()).active = current != null;
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.settings"), b ->
					minecraft.gui.setScreen(new DmSettingsScreen(this, settings))).bounds(x + 228, height - 26, 70, 20).build());
			addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(x + 302, height - 26, 60, 20).build());
		}
		private void send() {
			DirectMessages.Conversation current = conversation();
			String text = draft.trim();
			if (current == null || text.isEmpty()) return;
			String command = HotCommands.fill(settings.dmReplyCommand, Map.of("player", current.player));
			// The server's echo of the sent DM adds it to the conversation, so it is not added here.
			if (controller.chat.sendAll(minecraft, HotCommands.forSpeechAll(command, text))) {
				draft = "";
				reply.setValue("");
			}
		}
		@Override public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
			if (reply != null && reply.isFocused() && (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER)) {
				send();
				return true;
			}
			return super.keyPressed(event);
		}
		@Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
			scroll = Math.max(0, scroll + (int) Math.signum(scrollY) * 3);
			return true;
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			graphics.centeredText(font, title, width / 2, 10, 0xFFFFFFFF);
			int left = 116, top = 28, right = width - 8, bottom = height - 58;
			graphics.fill(left, top, right, bottom, 0x80000000);
			DirectMessages.Conversation current = conversation();
			if (current == null) {
				graphics.centeredText(font, Component.translatable("voiceinject.dm.empty"), (left + right) / 2, (top + bottom) / 2 - 4, 0xFFAAAAAA);
				return;
			}
			List<net.minecraft.util.FormattedCharSequence> lines = new ArrayList<>();
			List<Integer> colors = new ArrayList<>();
			for (DirectMessages.Message message : current.messages) {
				String who = message.incoming() ? current.player : Component.translatable("voiceinject.dm.you").getString();
				for (net.minecraft.util.FormattedCharSequence line : font.split(Component.literal(who + ": " + message.text()), right - left - 8)) {
					lines.add(line);
					colors.add(message.incoming() ? 0xFFFFFFFF : 0xFFAAAAAA);
				}
			}
			int lineHeight = font.lineHeight + 1, visible = (bottom - top - 8) / lineHeight;
			scroll = Math.min(scroll, Math.max(0, lines.size() - visible));
			int end = lines.size() - scroll, start = Math.max(0, end - visible);
			int y = bottom - 4 - (end - start) * lineHeight;
			for (int i = start; i < end; i++) {
				graphics.text(font, lines.get(i), left + 4, y, colors.get(i));
				y += lineHeight;
			}
			if (current.muted) graphics.text(font, Component.translatable("voiceinject.dm.muted"), left + 4, top + 4, 0xFFFF9090);
		}
		@Override public void onClose() { minecraft.gui.setScreen(parent); }
		@Override public boolean isPauseScreen() { return false; }
	}

	/** History, panel and reply settings for DMs, and the formats that recognize them. */
	public static final class DmSettingsScreen extends Screen {
		private final Screen parent;
		private final Config settings;
		private String replyDraft;
		private int formatPage;
		private Component error = Component.empty();
		DmSettingsScreen(Screen parent, Config settings) {
			super(Component.translatable("voiceinject.dm.settings.title"));
			this.parent = parent;
			this.settings = settings;
			this.replyDraft = settings.dmReplyCommand;
		}
		private int top() { return Math.max(24, height / 2 - 108); }
		@Override protected void init() {
			int left = width / 2 - 100, top = top();
			addRenderableWidget(Button.builder(Component.translatable(settings.dmSaveHistory ? "voiceinject.dm.history.saved" : "voiceinject.dm.history.session"), b -> {
				settings.dmSaveHistory = !settings.dmSaveHistory;
				if (settings.dmSaveHistory) DmHistory.save(); else DmHistory.delete();
				settings.save();
				rebuildWidgets();
			}).bounds(left, top, 98, 20).tooltip(Tooltip.create(Component.translatable("voiceinject.dm.history.tooltip"))).build());
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.panel", Component.translatable("voiceinject.dm.panel." + settings.dmPanel.name().toLowerCase(java.util.Locale.ROOT))), b -> {
				settings.dmPanel = DmPanel.values()[(settings.dmPanel.ordinal() + 1) % DmPanel.values().length];
				settings.save();
				rebuildWidgets();
			}).bounds(left + 102, top, 98, 20).build());
			EditBox reply = new EditBox(font, left, top + 36, 200, 20, Component.translatable("voiceinject.dm.reply_command"));
			reply.setMaxLength(HotCommands.COMMAND_LENGTH);
			reply.setValue(replyDraft);
			reply.setResponder(value -> replyDraft = value);
			addRenderableWidget(reply);
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.format.open"), b ->
					minecraft.gui.setScreen(new DmFormatScreen(this, settings))).bounds(left, top + 62, 200, 20).build());
			List<DirectMessages.Format> formats = settings.dmFormats;
			formatPage = Math.min(formatPage, Math.max(0, (formats.size() - 1) / 3));
			if (formats.size() > 3) addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.format.next"), b -> {
				formatPage = (formatPage + 1) % ((formats.size() + 2) / 3);
				rebuildWidgets();
			}).bounds(left + 160, top + 84, 40, 16).build());
			for (int i = formatPage * 3; i < Math.min(formats.size(), formatPage * 3 + 3); i++) {
				DirectMessages.Format format = formats.get(i);
				String label = Component.translatable(format.incoming() ? "voiceinject.dm.format.received" : "voiceinject.dm.format.sent").getString() + format.pattern();
				addRenderableWidget(Button.builder(Component.literal(font.plainSubstrByWidth(label, 190)), b -> {
					List<DirectMessages.Format> remaining = new ArrayList<>(settings.dmFormats);
					remaining.remove(format);
					settings.dmFormats = List.copyOf(remaining);
					settings.save();
					rebuildWidgets();
				}).bounds(left, top + 102 + (i - formatPage * 3) * 22, 200, 20).tooltip(Tooltip.create(Component.literal(format.pattern() + "\n")
						.append(Component.translatable("voiceinject.dm.format.remove")))).build());
			}
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.format.reset"), b -> {
				settings.dmFormats = DirectMessages.DEFAULT_FORMATS;
				settings.save();
				rebuildWidgets();
			}).bounds(left, top + 172, 98, 20).build());
			addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(left + 102, top + 172, 98, 20).build());
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			int top = top();
			graphics.centeredText(font, title, width / 2, top - 14, 0xFFFFFFFF);
			graphics.text(font, Component.translatable("voiceinject.dm.reply_command"), width / 2 - 100, top + 26, 0xFFCCCCCC);
			graphics.text(font, Component.translatable("voiceinject.dm.format.saved", settings.dmFormats.size()), width / 2 - 100, top + 88, 0xFFCCCCCC);
			graphics.centeredText(font, error, width / 2, top + 196, 0xFFFF5555);
		}
		@Override public void onClose() {
			String reply = replyDraft.trim();
			if (!Config.validReply(reply)) {
				error = Component.translatable("voiceinject.dm.reply_command.invalid");
				return;
			}
			settings.dmReplyCommand = reply;
			settings.save();
			minecraft.gui.setScreen(parent);
		}
		@Override public boolean isPauseScreen() { return false; }
	}

	/**
	 * Builds a DM format from a message already received: pick the message, click the sender's name, then the
	 * first word of the message. The pattern can then be edited, and is tested live against recent messages.
	 */
	public static final class DmFormatScreen extends Screen {
		private final Screen parent;
		private final Config settings;
		private String line;
		private int nameStart = -1, nameEnd = -1, messageStart = -1;
		private boolean incoming = true;
		private String pattern = "";
		private EditBox patternBox;
		DmFormatScreen(Screen parent, Config settings) {
			super(Component.translatable("voiceinject.dm.format.title"));
			this.parent = parent;
			this.settings = settings;
		}
		@Override protected void init() {
			int fieldWidth = Math.min(360, width - 32), left = (width - fieldWidth) / 2;
			if (line == null) {
				List<String> lines = dms.recentLines();
				int count = Math.min(lines.size(), Math.max(1, (height - 140) / 22));
				for (int i = 0; i < count; i++) {
					String each = lines.get(lines.size() - count + i);
					addRenderableWidget(Button.builder(Component.literal(font.plainSubstrByWidth(each, fieldWidth - 8)), b -> {
						line = each;
						nameStart = nameEnd = messageStart = -1;
						rebuildWidgets();
					}).bounds(left, 40 + i * 22, fieldWidth, 20).build());
				}
			} else {
				int x = left, y = 40;
				for (int[] token : DirectMessages.tokens(line)) {
					String word = line.substring(token[0], token[1]);
					int buttonWidth = Math.min(fieldWidth, font.width(word) + 8);
					if (x + buttonWidth > left + fieldWidth) { x = left; y += 20; }
					if (y > height - 130) break;
					Button button = addRenderableWidget(Button.builder(Component.literal(word), b -> pick(token)).bounds(x, y, buttonWidth, 18).build());
					button.active = !(token[0] <= nameStart && nameEnd <= token[1]) && token[0] != messageStart;
					x += buttonWidth + 2;
				}
				addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.format.other"), b -> {
					line = null;
					rebuildWidgets();
				}).bounds(left, height - 104, 100, 20).build());
				addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.format.restart"), b -> {
					nameStart = nameEnd = messageStart = -1;
					rebuildWidgets();
				}).bounds(left + 104, height - 104, 80, 20).build());
			}
			addRenderableWidget(Button.builder(Component.translatable(incoming ? "voiceinject.dm.format.incoming" : "voiceinject.dm.format.outgoing"), b -> {
				incoming = !incoming;
				rebuildWidgets();
			}).bounds(left + fieldWidth - 120, height - 104, 120, 20).tooltip(Tooltip.create(Component.translatable("voiceinject.dm.format.direction.tooltip"))).build());
			patternBox = new EditBox(font, left, height - 78, fieldWidth, 20, Component.translatable("voiceinject.dm.format.pattern"));
			patternBox.setMaxLength(512);
			patternBox.setValue(pattern);
			patternBox.setResponder(value -> pattern = value);
			patternBox.setHint(Component.translatable("voiceinject.dm.format.pattern.hint"));
			addRenderableWidget(patternBox);
			addRenderableWidget(Button.builder(Component.translatable("voiceinject.dm.format.save"), b -> {
				DirectMessages.Format format = DirectMessages.Format.of(pattern, incoming);
				if (format == null) return;
				List<DirectMessages.Format> formats = new ArrayList<>(settings.dmFormats);
				formats.add(format);
				settings.dmFormats = List.copyOf(formats);
				settings.save();
				onClose();
			}).bounds(width / 2 - 104, height - 26, 100, 20).build());
			addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose()).bounds(width / 2 + 4, height - 26, 100, 20).build());
		}
		/** First click marks the player's name, the second the first word of the message. */
		private void pick(int[] token) {
			if (nameStart < 0) {
				int[] name = DirectMessages.nameIn(line, token);
				if (name == null) return;
				nameStart = name[0];
				nameEnd = name[1];
			} else {
				messageStart = token[0];
				String built = DirectMessages.buildPattern(line, nameStart, nameEnd, messageStart);
				if (built == null) messageStart = -1;
				else pattern = built;
			}
			rebuildWidgets();
		}
		@Override public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			super.extractRenderState(graphics, mouseX, mouseY, partialTick);
			graphics.centeredText(font, title, width / 2, 8, 0xFFFFFFFF);
			String step = line == null ? (dms.recentLines().isEmpty() ? "voiceinject.dm.format.step.none" : "voiceinject.dm.format.step.pick")
					: nameStart < 0 ? "voiceinject.dm.format.step.name" : messageStart < 0 ? "voiceinject.dm.format.step.message" : "voiceinject.dm.format.step.check";
			graphics.centeredText(font, Component.translatable(step), width / 2, 24, 0xFFCCCCCC);
			String problem = DirectMessages.problem(pattern);
			Component status;
			int color;
			if (problem != null) {
				status = Component.translatable("voiceinject.dm.format.problem." + problem);
				color = 0xFFFF5555;
			} else {
				DirectMessages.Format format = DirectMessages.Format.of(pattern, incoming);
				long matches = dms.recentLines().stream().filter(each -> DirectMessages.parse(each, List.of(format)) != null).count();
				DirectMessages.Parsed sample = line == null ? null : DirectMessages.parse(line, List.of(format));
				status = sample != null
						? Component.translatable("voiceinject.dm.format.match", sample.player(), sample.message(), matches, dms.recentLines().size())
						: Component.translatable(line == null ? "voiceinject.dm.format.count" : "voiceinject.dm.format.nomatch", matches, dms.recentLines().size());
				color = sample != null ? 0xFF80FF80 : 0xFFFFFF55;
			}
			graphics.centeredText(font, Component.literal(font.plainSubstrByWidth(status.getString(), width - 16)), width / 2, height - 52, color);
		}
		@Override public void onClose() { minecraft.gui.setScreen(parent); }
		@Override public boolean isPauseScreen() { return false; }
	}

	public static final class Keybinds {
		public static KeyMapping.Category category;
		public static KeyMapping record;
		public static KeyMapping openConfig;
		public static KeyMapping cycleAlternative;
		public static KeyMapping cycleHotCommand;
		public static KeyMapping sendHotCommand;
		public static KeyMapping cycleProfile;
		public static KeyMapping openDms;

		private Keybinds() {
		}

		/** Another mod's mapping on the same key as ours, or null. Vanilla mappings may share, as C does with Save Hotbar. */
		static KeyMapping modConflict(Minecraft client, KeyMapping key) {
			if (key.isUnbound()) return null;
			for (KeyMapping other : client.options.keyMappings) {
				if (other.getCategory() != category && !other.getCategory().id().getNamespace().equals("minecraft") && other.same(key)) return other;
			}
			return null;
		}

		public static void register() {
			category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "voice"));
			cycleHotCommand = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.voiceinject.cycle_hot_command",
					InputConstants.Type.KEYSYM, InputConstants.KEY_C, category));
			sendHotCommand = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.voiceinject.send_hot_command",
					InputConstants.Type.KEYSYM, InputConstants.KEY_H, category));
			// Unbound by default: most players switch profiles in the Hot commands menu.
			cycleProfile = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.voiceinject.cycle_profile",
					InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), category));
			if (DMS_ENABLED) openDms = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.voiceinject.open_dms",
					InputConstants.Type.KEYSYM, InputConstants.KEY_J, category));

			record = KeyMappingHelper.registerKeyMapping(new KeyMapping(
					"key.voiceinject.record",
					InputConstants.Type.KEYSYM,
					InputConstants.KEY_V,
					category
			));

			cycleAlternative = KeyMappingHelper.registerKeyMapping(new KeyMapping(
					"key.voiceinject.cycle_alternative",
					InputConstants.Type.KEYSYM,
					InputConstants.KEY_B,
					category
			));

			openConfig = KeyMappingHelper.registerKeyMapping(new KeyMapping(
					"key.voiceinject.open_config",
					InputConstants.Type.KEYSYM,
					InputConstants.KEY_O,
					category
			));
		}
	}

	/** Captures PCM from a fresh microphone stream for each recording. */
	public static final class MicrophoneCapture {
		private static final int MAX_SECONDS = 30;
		private static final int READ_CHUNK = 4096;
		private static final long JOIN_TIMEOUT_MS = 500L;

		private final Config config;
		private final AtomicBoolean recording = new AtomicBoolean();
		private final AtomicInteger session = new AtomicInteger();
		/** Bytes and loudest sample of the current recording, for the length cap and the log; the audio itself goes to the listener. */
		private volatile int captured, peak;
		private volatile TargetDataLine line;
		private volatile Process pulseProcess;
		private volatile InputStream pulseStream;
		private volatile Thread worker;
		private volatile float sampleRate = 16000f;

		public record AudioClip(byte[] pcm, float sampleRate) {}
		public MicrophoneCapture(Config config) { this.config = config; }
		public boolean isRecording() { return recording.get(); }
		public void warmUp() { /* The stream is opened only while recording. */ }
		/** Last result of {@link #availableSources}, so starting a recording need not run pactl. */
		private static volatile List<String> knownSources;
		public static List<String> availableSources() {
			List<String> sources = new ArrayList<>();
			sources.add("@DEFAULT_SOURCE@");
			if (!isLinux()) return sources;
			try {
				Process query = new ProcessBuilder("pactl", "list", "short", "sources")
						.redirectError(ProcessBuilder.Redirect.DISCARD).start();
				// Runs on the render thread: a stuck sound server must not freeze the game.
				if (!query.waitFor(1, TimeUnit.SECONDS)) {
					query.destroyForcibly();
					LOGGER.warn("pactl did not answer within a second; listing only the default microphone");
					return List.copyOf(sources);
				}
				try (var reader = query.inputReader()) {
					reader.lines().map(line -> line.split("\\t"))
							.filter(columns -> columns.length > 1 && !columns[1].endsWith(".monitor"))
							.map(columns -> columns[1]).filter(source -> !sources.contains(source))
							.forEach(sources::add);
				}
				// Only a complete listing is cached; a failed one would hide the saved microphone.
				knownSources = List.copyOf(sources);
			} catch (IOException e) {
				LOGGER.debug("PulseAudio source listing unavailable", e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return List.copyOf(sources);
		}
		/** Starts recording; each captured chunk also goes to {@code listener}, on the microphone thread. */
		public boolean start(java.util.function.Consumer<AudioClip> listener) {
			if (!recording.compareAndSet(false, true)) return false;
			captured = 0;
			peak = 0;
			TargetDataLine opened = null;
			InputStream input = null;
			Process process = null;
			try {
				if (isLinux()) {
					try {
						String source = usablePulseSource();
						process = new ProcessBuilder("parec",
								"--device=" + source,
								"--client-name=voiceinject", "--stream-name=Minecraft voice recognition",
								// Without a latency the sound server sends 2 s fragments and drops the last one on stop.
								"--rate=16000", "--format=s16le", "--channels=1", "--raw", "--latency-msec=50")
								.redirectError(ProcessBuilder.Redirect.DISCARD).start();
						input = process.getInputStream();
						// No wait for parec here: that froze the game for 100 ms per recording. The capture thread
						// falls back to Java Sound if parec ends before sending any audio.
						sampleRate = 16000f;
						LOGGER.info("Recording with PulseAudio/PipeWire source {}", source);
					} catch (IOException e) {
						LOGGER.warn("parec is unavailable; falling back to Java Sound: {}", e.toString());
						if (input != null) try { input.close(); } catch (IOException ignored) {}
						if (process != null) process.destroyForcibly();
						input = null;
						process = null;
						opened = openLine();
						opened.start();
						sampleRate = opened.getFormat().getSampleRate();
					}
				} else {
					opened = openLine();
					opened.start();
					sampleRate = opened.getFormat().getSampleRate();
				}
			} catch (LineUnavailableException | RuntimeException e) {
				recording.set(false);
				if (opened != null) closeQuietly(opened);
				if (process != null) process.destroyForcibly();
				LOGGER.error("Could not start microphone recording", e);
				return false;
			}
			int id;
			synchronized (session) {
				id = session.incrementAndGet();
				line = opened;
				pulseProcess = process;
				pulseStream = input;
			}
			TargetDataLine captureLine = opened;
			InputStream captureStream = input;
			Process captureProcess = process;
			Thread capture = new Thread(() -> captureLoop(id, captureLine, captureStream, captureProcess, listener), "voiceinject-mic");
			capture.setDaemon(true);
			worker = capture;
			capture.start();
			LOGGER.debug("Microphone recording started");
			return true;
		}
		public CompletableFuture<AudioClip> stop() {
			if (!recording.compareAndSet(true, false)) {
				return CompletableFuture.completedFuture(new AudioClip(new byte[0], sampleRate));
			}
			TargetDataLine currentLine = line;
			InputStream currentStream = pulseStream;
			Process currentProcess = pulseProcess;
			if (currentLine != null) closeQuietly(currentLine);
			if (currentProcess != null) currentProcess.destroy();
			if (currentStream != null) try { currentStream.close(); } catch (IOException ignored) {}
			Thread currentWorker = worker;
			if (currentWorker != null && currentWorker != Thread.currentThread()) {
				try { currentWorker.join(JOIN_TIMEOUT_MS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
			}
			synchronized (session) {
				session.incrementAndGet();
				if (line == currentLine) line = null;
				if (pulseStream == currentStream) pulseStream = null;
				if (pulseProcess == currentProcess) pulseProcess = null;
			}
			worker = null;
			LOGGER.info("Microphone recording stopped ({} bytes at {} Hz, peak {})", captured, (int) sampleRate, peak);
			return CompletableFuture.completedFuture(new AudioClip(new byte[0], sampleRate));
		}
		public boolean hasCompletedRecording() { return false; }
		public void discard() {
			if (recording.get()) stop();
		}
		public void close() { discard(); }

		private void captureLoop(int id, TargetDataLine opened, InputStream input, Process process,
				java.util.function.Consumer<AudioClip> listener) {
			try {
				float rate = sampleRate;
				int maximum = (int) rate * 2 * MAX_SECONDS;
				boolean heard = false;
				// A pipe read can end mid-sample; the odd byte waits at the front of the next read.
				int carry = 0;
				byte[] chunk = new byte[READ_CHUNK];
				while (recording.get() && session.get() == id) {
					int count = input != null ? input.read(chunk, carry, chunk.length - carry) : opened.read(chunk, 0, chunk.length);
					if (count <= 0) {
						if (input == null || heard || !recording.get() || session.get() != id) break;
						// parec ended before sending audio (no sound server, missing device): use Java Sound instead.
						LOGGER.warn("parec stopped before sending audio; falling back to Java Sound");
						input.close();
						input = null;
						process.destroyForcibly();
						opened = openLine();
						opened.start();
						synchronized (session) {
							if (session.get() != id) break;
							line = opened;
						}
						rate = opened.getFormat().getSampleRate();
						sampleRate = rate;
						maximum = (int) rate * 2 * MAX_SECONDS;
						continue;
					}
					heard = true;
					int whole = (carry + count) & ~1;
					if (session.get() != id || captured >= maximum) break;
					int kept = Math.min(whole, maximum - captured);
					captured += kept;
					peak = Math.max(peak, peakAmplitude(chunk, kept));
					if (kept > 0) listener.accept(new AudioClip(java.util.Arrays.copyOf(chunk, kept), rate));
					carry = carry + count - whole;
					if (carry == 1) chunk[0] = chunk[whole];
				}
			} catch (LineUnavailableException e) {
				LOGGER.error("Could not start microphone recording", e);
			} catch (IOException | RuntimeException e) {
				if (recording.get()) LOGGER.error("Microphone capture failed", e);
			} finally {
				if (opened != null) closeQuietly(opened);
				if (input != null) try { input.close(); } catch (IOException ignored) {}
				if (process != null) process.destroyForcibly();
			}
		}

		private String usablePulseSource() {
			String requested = config.microphoneSource;
			if (requested == null || requested.isBlank() || requested.equals("@DEFAULT_SOURCE@")) {
				return "@DEFAULT_SOURCE@";
			}
			List<String> known = knownSources;
			if ((known != null ? known : availableSources()).contains(requested)) return requested;
			LOGGER.warn("Saved microphone source '{}' is unavailable on this computer; using the system default", requested);
			return "@DEFAULT_SOURCE@";
		}

		private static int peakAmplitude(byte[] pcm, int length) {
			int peak = 0;
			for (int i = 0; i + 1 < length; i += 2) {
				int sample = Math.abs((short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8)));
				if (sample > peak) peak = sample;
			}
			return peak;
		}
		private static TargetDataLine openLine() throws LineUnavailableException {
			for (float rate : new float[] {16000f, 48000f, 44100f}) {
				AudioFormat format = new AudioFormat(rate, 16, 1, true, false);
				DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
				if (!AudioSystem.isLineSupported(info)) continue;
				TargetDataLine candidate = null;
				try {
					candidate = (TargetDataLine) AudioSystem.getLine(info);
					candidate.open(format);
					return candidate;
				} catch (LineUnavailableException e) {
					if (candidate != null) candidate.close();
				}
			}
			throw new LineUnavailableException("No supported microphone input");
		}

		private static void closeQuietly(TargetDataLine current) {
			try { current.stop(); } catch (RuntimeException ignored) {}
			try { current.flush(); } catch (RuntimeException ignored) {}
			try { current.close(); } catch (RuntimeException ignored) {}
		}

		private static boolean isLinux() {
			return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("linux");
		}
	}

	/** Converts captured audio into chat text. */
	public static final class SpeechToText {
		private static final float TARGET_RATE = 16000f;
		/** File in a model folder installed by this version: unpacked from a zip whose SHA-256 matched. */
		private static final String VERIFIED_MARKER = ".voiceinject-verified";

		private final Config config;
		private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
			Thread thread = new Thread(runnable, "voiceinject-stt");
			thread.setDaemon(true);
			return thread;
		});
		private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor(runnable -> {
			Thread thread = new Thread(runnable, "voiceinject-model-download");
			thread.setDaemon(true);
			return thread;
		});
		/** Models being downloaded, with their progress for the settings menu. */
		private final Map<SpeechModel, Progress> downloads = new ConcurrentHashMap<>();
		/** Models whose last download failed, until the player tries again. */
		private final Set<SpeechModel> failed = ConcurrentHashMap.newKeySet();

		private volatile Model model;
		private volatile SpeechModel loadedModel;

		public SpeechToText(Config config) {
			// Nothing is downloaded until the player agrees on ModelConsentScreen.
			this.config = config;
		}

		/** Bytes received of total (-1 when the server does not say), or unpacking once the download is verified. */
		record Progress(long received, long total, boolean unpacking) {}

		Progress progress(SpeechModel selected) { return downloads.get(selected); }
		boolean failed(SpeechModel selected) { return failed.contains(selected); }
		boolean installed(SpeechModel selected) { return modelReady(selected); }
		/** Whether the selected model is in memory, so recording starts decoding at once. */
		boolean loaded() { return model != null && loadedModel == config.speechModel; }

		static final class ModelUnavailableException extends Exception {
			final SpeechModel speechModel;
			final boolean downloading;
			ModelUnavailableException(SpeechModel speechModel, boolean downloading) {
				super((downloading ? "Recognition model is still downloading: " : "Recognition model is not downloaded: ") + speechModel);
				this.speechModel = speechModel;
				this.downloading = downloading;
			}
		}

		/** True when the model is neither on disk nor downloading, so the player must be asked first. */
		boolean needsConsent(SpeechModel selected) {
			return !modelReady(selected) && !downloads.containsKey(selected);
		}

		/** Downloads the model in the background. Call only after the player has agreed. */
		void prepare(SpeechModel selected) {
			if (modelReady(selected) || downloads.putIfAbsent(selected, new Progress(0, -1, false)) != null) {
				return;
			}
			failed.remove(selected);
			downloadExecutor.execute(() -> {
				try {
					ensureModelOnDisk(selected);
					LOGGER.info("Downloaded {} Vosk model", selected);
				} catch (Exception e) {
					failed.add(selected);
					LOGGER.error("Could not download {} Vosk model", selected, e);
				} finally {
					downloads.remove(selected);
				}
				// The player was told to record again when it finishes, so say when that is.
				boolean ok = !failed.contains(selected);
				Minecraft client = Minecraft.getInstance();
				client.execute(() -> {
					if (client.player == null) return;
					VoiceController.showStatus(client, Component.translatable(ok ? "voiceinject.model_ready" : "voiceinject.model_failed", modelName(selected)));
					if (ok) preload();
				});
			});
		}

		private boolean modelReady(SpeechModel selected) {
			return !downloads.containsKey(selected) && isModelReady(modelsDir().resolve(selected.directory()));
		}

		private static Path modelsDir() {
			return FabricLoader.getInstance().getConfigDir().resolve("voiceinject");
		}

		/**
		 * Starts recognizing a recording. Audio is decoded as it is captured, so after the player stops talking only
		 * the end of the speech is left to decode; the model also loads while they talk. Call {@link Recognition#finish}
		 * or {@link Recognition#cancel} exactly once.
		 */
		Recognition begin() {
			SpeechModel selected = config.speechModel;
			if (!modelReady(selected)) {
				return new Recognition(new ModelUnavailableException(selected, downloads.containsKey(selected)));
			}
			Recognition recognition = new Recognition(null);
			executor.execute(() -> recognition.open(selected));
			return recognition;
		}

		/** One recording being recognized. Its state is touched only on the recognition thread, in submission order. */
		final class Recognition implements java.util.function.Consumer<MicrophoneCapture.AudioClip> {
			private Recognizer recognizer;
			private Exception failure;
			/** Words heard so far, shown while recording; written on the recognition thread. */
			private volatile String partial = "";
			String partial() { return partial; }
			/** Words from stretches Vosk already closed at a pause; its final result holds only what came after. */
			private String heard = "";

			private Recognition(Exception failure) { this.failure = failure; }

			private void open(SpeechModel selected) {
				try {
					recognizer = new Recognizer(ensureModel(selected), TARGET_RATE);
					recognizer.setMaxAlternatives(10);
				} catch (Exception e) {
					failure = e;
					close();
				}
			}

			/** Called on the microphone thread with each captured chunk. */
			@Override public void accept(MicrophoneCapture.AudioClip chunk) {
				executor.execute(() -> {
					if (recognizer == null) return;
					try {
						byte[] sixteenKhz = to16kHz(chunk.pcm(), chunk.sampleRate());
						if (recognizer.acceptWaveForm(sixteenKhz, sixteenKhz.length)) {
							// A pause closed this stretch: keep its best (rescored) text, so live and final agree.
							List<String> closed = extractAlternatives(recognizer.getResult());
							if (!closed.isEmpty()) heard = joined(heard, closed.get(0));
							partial = heard;
							return;
						}
						// Measured at well under a millisecond, so it is refreshed with every chunk.
						JsonElement parsed = JsonParser.parseString(recognizer.getPartialResult());
						JsonElement text = parsed.isJsonObject() ? parsed.getAsJsonObject().get("partial") : null;
						if (text != null && text.isJsonPrimitive()) partial = joined(heard, text.getAsString());
					} catch (RuntimeException e) {
						failure = e;
						close();
					}
				});
			}

			CompletableFuture<List<String>> finish() {
				return CompletableFuture.supplyAsync(() -> {
					try {
						if (failure != null) throw new java.util.concurrent.CompletionException(failure);
						if (recognizer == null) return List.<String>of();
						List<String> text = withPrefix(heard, extractAlternatives(recognizer.getFinalResult()));
						// Never log the words themselves: players share latest.log when asking for help.
						LOGGER.info("Speech recognition finished with {} predictions", text.size());
						return text;
					} finally {
						// Freeing the decoder takes 5-7 ms; queued so the result is not held back by it.
						executor.execute(this::close);
					}
				}, executor);
			}

			void cancel() { executor.execute(this::close); }

			private void close() {
				if (recognizer == null) return;
				recognizer.close();
				recognizer = null;
			}
		}

		private Model ensureModel(SpeechModel selected) throws IOException, ModelUnavailableException {
			if (model != null && loadedModel == selected) {
				return model;
			}
			if (!modelReady(selected)) {
				throw new ModelUnavailableException(selected, downloads.containsKey(selected));
			}
			LibVosk.setLogLevel(LogLevel.WARNINGS);
			Path modelDir = modelsDir().resolve(selected.directory());
			// Free the old model before loading the new one, so two models never sit in memory together.
			closeModel();
			// Installs from before folders were skipped still have them; Vosk would load them into memory.
			for (String folder : selected.skippedFolders()) deleteRecursively(modelDir.resolve(folder));
			LOGGER.info("Loading {} Vosk model from {}", selected, modelDir);
			try {
				model = new Model(modelDir.toString());
			} catch (IOException e) {
				// A verified install is complete, so a failure there is environmental and a re-download would fail the same way.
				if (Files.exists(modelDir.resolve(VERIFIED_MARKER))) throw e;
				// An unmarked install may have been cut short by an older version; remove it so the player is offered a fresh download.
				LOGGER.error("Could not load {} Vosk model; deleting it so it can be downloaded again", selected, e);
				deleteRecursively(modelDir);
				throw new ModelUnavailableException(selected, false);
			}
			loadedModel = selected;
			LOGGER.info("Vosk model loaded: {}", selected);
			return model;
		}

		/** Loads the selected model in the background if voice input is on and the model is installed. */
		void preload() {
			SpeechModel selected = config.speechModel;
			if (!config.speechEnabled || !modelReady(selected)) return;
			executor.execute(() -> {
				try { ensureModel(selected); }
				catch (Exception e) { LOGGER.warn("Could not preload {} Vosk model", selected, e); }
			});
		}

		/** Frees the loaded model, for example after leaving a world. Runs after any transcription in progress. */
		void unload() {
			executor.execute(this::closeModel);
		}

		private void closeModel() {
			Model previous = model;
			model = null;
			loadedModel = null;
			if (previous == null) return;
			try {
				previous.close();
				LOGGER.info("Vosk model unloaded");
			} catch (RuntimeException e) {
				LOGGER.warn("Could not close Vosk model", e);
			}
		}

		private Path ensureModelOnDisk(SpeechModel selected) throws IOException {
			Path parent = modelsDir();
			Path modelDir = parent.resolve(selected.directory());
			if (isModelReady(modelDir)) {
				return modelDir;
			}
			deleteRecursively(modelDir);
			Files.createDirectories(parent);
			// Work files sit next to the model, not in /tmp, which is often RAM-backed; leftovers from a killed game are replaced here.
			Path zip = parent.resolve(selected.directory() + ".zip.part");
			Path staging = parent.resolve(selected.directory() + ".extracting");
			deleteRecursively(staging);
			LOGGER.info("Downloading {} Vosk model ({}) from {}", selected, selected.downloadSize(), selected.downloadUri());
			try {
				download(selected, zip);
				downloads.computeIfPresent(selected, (key, progress) -> new Progress(progress.received(), progress.total(), true));
				unzip(zip, staging, selected);
				Path extracted = staging.resolve(selected.directory());
				if (!isModelReady(extracted)) {
					throw new IOException("Vosk model missing after extract: " + extracted);
				}
				// Marked before the move, so the mark only ever appears on a complete, checksum-verified install.
				Files.writeString(extracted.resolve(VERIFIED_MARKER), selected.sha256());
				// The model appears all at once, so a half-extracted folder is never mistaken for a ready one.
				Files.move(extracted, modelDir, StandardCopyOption.ATOMIC_MOVE);
			} finally {
				Files.deleteIfExists(zip);
				deleteRecursively(staging);
			}
			return modelDir;
		}

		private static boolean isModelReady(Path modelDir) {
			return Files.isRegularFile(modelDir.resolve("conf").resolve("model.conf"))
					&& Files.isRegularFile(modelDir.resolve("am").resolve("final.mdl"));
		}

		private void download(SpeechModel selected, Path dest) throws IOException {
			// HttpURLConnection follows redirects but never from HTTPS to HTTP.
			HttpURLConnection connection = (HttpURLConnection) selected.downloadUri().toURL().openConnection();
			connection.setConnectTimeout(30_000);
			// A stalled transfer fails after a minute instead of showing "downloading" until the game restarts.
			connection.setReadTimeout(60_000);
			MessageDigest digest;
			try {
				int status = connection.getResponseCode();
				if (status < 200 || status >= 300) {
					throw new IOException("Download failed: HTTP " + status);
				}
				try { digest = MessageDigest.getInstance("SHA-256"); }
				catch (NoSuchAlgorithmException e) { throw new IOException(e); }
				long total = connection.getContentLengthLong();
				try (InputStream body = new DigestInputStream(connection.getInputStream(), digest);
						OutputStream out = Files.newOutputStream(dest)) {
					byte[] chunk = new byte[1 << 16];
					long received = 0;
					for (int count; (count = body.read(chunk)) != -1; ) {
						out.write(chunk, 0, count);
						received += count;
						downloads.put(selected, new Progress(received, total, false));
					}
				}
			} finally {
				connection.disconnect();
			}
			String actual = HexFormat.of().formatHex(digest.digest());
			if (!actual.equals(selected.sha256())) {
				throw new IOException("Downloaded model failed its checksum (expected " + selected.sha256() + ", got " + actual + ")");
			}
		}

		private static void unzip(Path zipFile, Path destDir, SpeechModel selected) throws IOException {
			Path destAbs = destDir.toAbsolutePath().normalize();
			List<Path> skipped = selected.skippedFolders().stream().map(folder -> destAbs.resolve(selected.directory()).resolve(folder)).toList();
			try (InputStream in = Files.newInputStream(zipFile); ZipInputStream zis = new ZipInputStream(in)) {
				ZipEntry entry;
				while ((entry = zis.getNextEntry()) != null) {
					Path out = destAbs.resolve(entry.getName()).normalize();
					if (!out.startsWith(destAbs)) {
						throw new IOException("Zip entry outside target: " + entry.getName());
					}
					if (skipped.stream().anyMatch(out::startsWith)) {
						continue;
					}
					if (entry.isDirectory()) {
						Files.createDirectories(out);
					} else {
						Files.createDirectories(out.getParent());
						Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
					}
					zis.closeEntry();
				}
			}
		}

		private static void deleteRecursively(Path root) throws IOException {
			if (!Files.exists(root)) {
				return;
			}
			try (Stream<Path> walk = Files.walk(root)) {
				for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
					Files.deleteIfExists(path);
				}
			} catch (RuntimeException e) {
				if (e.getCause() instanceof IOException io) {
					throw io;
				}
				throw e;
			}
		}

		private static byte[] to16kHz(byte[] pcm, float fromRate) {
			if (pcm.length < 2 || fromRate <= 0f || Math.abs(fromRate - TARGET_RATE) < 1f) {
				return pcm;
			}
			int srcSamples = pcm.length / 2;
			int dstSamples = Math.max(1, (int) (srcSamples * (TARGET_RATE / fromRate)));
			byte[] out = new byte[dstSamples * 2];
			double step = fromRate / TARGET_RATE;
			for (int i = 0; i < dstSamples; i++) {
				// Average every source sample this output sample covers: a box low-pass that keeps
				// 48/44.1 kHz noise above 8 kHz from folding into the speech band.
				int start = Math.min((int) (i * step), srcSamples - 1);
				int end = Math.max(start + 1, Math.min(srcSamples, (int) ((i + 1) * step)));
				long sum = 0;
				for (int j = start; j < end; j++) sum += readLe16(pcm, j);
				writeLe16(out, i, (int) Math.round((double) sum / (end - start)));
			}
			return out;
		}

		private static int readLe16(byte[] pcm, int sampleIndex) {
			int i = sampleIndex * 2;
			return (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
		}

		private static void writeLe16(byte[] out, int sampleIndex, int sample) {
			int i = sampleIndex * 2;
			out[i] = (byte) sample;
			out[i + 1] = (byte) (sample >> 8);
		}

		static String joined(String before, String after) {
			return before.isBlank() ? after.trim() : after.isBlank() ? before.trim() : before.trim() + " " + after.trim();
		}

		/** Each alternative for the last stretch, after the words already closed; just those words if it heard nothing more. */
		static List<String> withPrefix(String heard, List<String> alternatives) {
			if (alternatives.isEmpty()) return heard.isBlank() ? List.of() : List.of(heard.trim());
			return alternatives.stream().map(each -> joined(heard, each)).distinct().toList();
		}

		static List<String> extractAlternatives(String json) {
			List<String> options = new ArrayList<>();
			if (json == null || json.isBlank()) return options;
			JsonElement element = JsonParser.parseString(json);
			if (!element.isJsonObject()) return options;
			JsonElement alternatives = element.getAsJsonObject().get("alternatives");
			if (alternatives != null && alternatives.isJsonArray()) {
				for (JsonElement alternative : alternatives.getAsJsonArray()) {
					addAlternative(options, alternative);
				}
			}
			if (options.isEmpty()) addAlternative(options, element);
			return List.copyOf(options);
		}

		private static void addAlternative(List<String> options, JsonElement element) {
			if (!element.isJsonObject()) return;
			JsonElement text = element.getAsJsonObject().get("text");
			if (text == null || !text.isJsonPrimitive() || !text.getAsJsonPrimitive().isString()) return;
			String value = text.getAsString().trim();
			if (!value.isEmpty() && !options.contains(value)) options.add(value);
		}

	}

	/** Sends recognized text as the local player. */
	public static final class ChatInjector {
		private final Config config;
		public ChatInjector(Config config) { this.config = config; }
		private final java.util.ArrayDeque<String> queued = new java.util.ArrayDeque<>();
		private final java.util.Random random = new java.util.Random();
		private int wait;
		/** Our estimate of the server's chat spam counter for this connection. */
		private int spam;

		public boolean send(Minecraft client, String text) {
			if (client.player == null) {
				return false;
			}

			String message = text == null ? "" : text.trim();
			if (message.isEmpty()) {
				return false;
			}

			if (message.length() > 256) {
				client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.hot.too_long"), false);
				return false;
			}
			spam += HotCommands.SPAM_PER_MESSAGE;
			if (message.startsWith("/")) {
				client.player.connection.sendCommand(message.substring(1));
			} else {
				client.player.connection.sendChat(message);
			}
			return true;
		}

		/**
		 * Sends the first message now and the rest a random 0.5 to 0.6 seconds apart, or none when any is empty
		 * or too long. A new batch replaces whatever is still waiting from the last one.
		 */
		public boolean sendAll(Minecraft client, List<String> messages) {
			if (client.player == null || messages.isEmpty()) return false;
			for (String text : messages) {
				String message = text == null ? "" : text.trim();
				if (message.isEmpty()) return false;
				if (message.length() > 256) {
					client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.hot.too_long"), false);
					return false;
				}
			}
			if (!HotCommands.safeToSend(spam, messages.size(), config.delayMinTicks)) {
				client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.slow_down"), false);
				return false;
			}
			queued.clear();
			if (!send(client, messages.get(0))) return false;
			queued.addAll(messages.subList(1, messages.size()));
			wait = HotCommands.spacingTicks(random, config.delayMinTicks, config.delayMaxTicks);
			return true;
		}

		/** Sends the next waiting message when its pause is over; call once per client tick. */
		public void tick(Minecraft client) {
			if (spam > 0) spam--;
			if (queued.isEmpty() || --wait > 0) return;
			if (!send(client, queued.poll())) queued.clear();
			wait = HotCommands.spacingTicks(random, config.delayMinTicks, config.delayMaxTicks);
		}

		/** Drops waiting messages, for example after leaving a world. */
		public void clear() { queued.clear(); spam = 0; }
	}

	/**
	 * Polls keybinds each client tick and drives a recording session.
	 *
	 * Hold: edge-trigger on press/release via {@link KeyMapping#isDown()}.
	 * Tap:  consume each press via {@link KeyMapping#consumeClick()}.
	 */
	public static final class VoiceController {
		private final Config config;
		private final MicrophoneCapture microphone;
		private final SpeechToText speechToText;
		private final ChatInjector chat;

		private boolean holdWasDown;
		private List<String> pending = List.of();
		private int selected;
		private int announcedSelection = -1;
		private int hotCommand = -1;
		/** The conversation recordings reply to, chosen with C after the hot commands; null for none. */
		private String dmTarget;
		private int session;
		private int transcription;
		/** The transcription whose result is still on its way; H waits for it. Stale once transcription moves on. */
		private int awaitedTranscription = -1;
		private Object connection;
		private boolean showConfigOnBoot = true;
		/** The record key shares its key with another mod this tick, so holding it must not record. */
		private boolean recordBlocked;
		/** Recognition of the recording in progress; finished on release, cancelled when the recording is thrown away. */
		private SpeechToText.Recognition recognition;

		public VoiceController(Config config, MicrophoneCapture microphone, SpeechToText speechToText, ChatInjector chat) {
			this.config = config;
			this.microphone = microphone;
			this.speechToText = speechToText;
			this.chat = chat;
		}

		public void tick(Minecraft client) {
			if (showConfigOnBoot && client.gui.overlay() == null && client.gui.screen() != null) {
				showConfigOnBoot = false;
				Screen parent = client.gui.screen();
				client.gui.setScreen(new ConfigScreen(parent, config));
				drainClicks();
				return;
			}
			if (client.player == null || connection != client.player.connection) {
				// Leaving a world frees the model's memory; switching servers keeps it loaded.
				if (connection != null && client.player == null) speechToText.unload();
				if (connection != null) {
					// Leaving a server: keep DM history only if the player chose to save it.
					if (DMS_ENABLED && config.dmSaveHistory) DmHistory.save();
					else dms.clear();
				}
				connection = client.player == null ? null : client.player.connection;
				session++;
				transcription++;
				pending = List.of();
				announcedSelection = -1;
				hotCommand = -1;
				dmTarget = null;
				holdWasDown = false;
				chat.clear();
				microphone.close();
				cancelRecognition();
				if (client.player != null) {
					microphone.warmUp();
					// Load the model on joining, so the first recording does not wait for it.
					speechToText.preload();
				}
				drainClicks();
				return;
			}
			chat.tick(client);
			while (Keybinds.openConfig.consumeClick()) {
				if (client.gui.screen() == null) {
					session++;
					transcription++;
					pending = List.of();
					announcedSelection = -1;
					hotCommand = -1;
					dmTarget = null;
					microphone.discard();
					cancelRecognition();
					holdWasDown = false;
					client.gui.hud.setOverlayMessage(Component.empty(), false);
					client.gui.setScreen(new ConfigScreen(null, config));
					drainClicks();
					return;
				}
			}
			recordBlocked = ignoreConflictingKeys(client);
			if (microphone.hasCompletedRecording()) { finishSession(client); return; }
			while (Keybinds.cycleHotCommand.consumeClick()) {
				if (client.gui.screen() == null) {
					cycleTarget();
					client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.hot.selected", targetLabel()), false);
				}
			}
			while (Keybinds.openDms != null && Keybinds.openDms.consumeClick()) {
				if (client.gui.screen() == null) {
					client.gui.setScreen(new DmScreen(null, config));
					drainClicks();
					return;
				}
			}
			while (Keybinds.cycleProfile.consumeClick()) {
				if (client.gui.screen() == null) {
					config.profile = (config.profile + 1) % config.profiles.size();
					hotCommand = -1;
					dmTarget = null;
					config.save();
					client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.profile.selected",
							config.profiles.get(config.profile).name()), false);
				}
			}
			while (Keybinds.sendHotCommand.consumeClick()) {
				if (client.gui.screen() == null && hotCommand >= 0 && sendSelected(client)) {
					while (Keybinds.sendHotCommand.consumeClick()) {}
					break;
				}
			}

			while (Keybinds.cycleAlternative.consumeClick()) {
				if (!pending.isEmpty() && client.gui.screen() == null) {
					selected = (selected + 1) % (pending.size() + 1);
				}
			}
			if (!pending.isEmpty()) showPreview(client);

			if (config.mode == RecordingMode.HOLD) {
				tickHold(client);
			} else {
				tickTap(client);
			}
		}

		/**
		 * Drops presses of VoiceInject's action keys while another mod (such as a voice chat push-to-talk) uses the
		 * same key, so pressing that key never also records or sends. Returns whether the record key is blocked.
		 */
		private static boolean ignoreConflictingKeys(Minecraft client) {
			boolean recordBlocked = false;
			for (KeyMapping key : allKeys()) {
				KeyMapping other = Keybinds.modConflict(client, key);
				if (other == null) continue;
				recordBlocked |= key == Keybinds.record;
				boolean pressed = false;
				while (key.consumeClick()) pressed = true;
				if (pressed && client.gui.screen() == null) {
					client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.key_conflict",
							key.getTranslatedKeyMessage(), Component.translatable(other.getName())), false);
				}
			}
			return recordBlocked;
		}

		/** VoiceInject's action keys, which give way to another mod using the same key. */
		private static KeyMapping[] allKeys() {
			return java.util.stream.Stream.of(Keybinds.record, Keybinds.cycleAlternative, Keybinds.cycleHotCommand,
					Keybinds.sendHotCommand, Keybinds.cycleProfile, Keybinds.openDms).filter(java.util.Objects::nonNull).toArray(KeyMapping[]::new);
		}

		private void cancelRecognition() {
			if (recognition != null) recognition.cancel();
			recognition = null;
		}

		/** C order: each hot command, then each conversation (most recent first), then normal chat. */
		private void cycleTarget() {
			List<String> players = dms.recent().stream().map(conversation -> conversation.player).toList();
			int size = config.hotCommands().size();
			if (dmTarget != null) {
				int index = players.indexOf(dmTarget);
				dmTarget = index >= 0 && index + 1 < players.size() ? players.get(index + 1) : null;
			} else if (hotCommand >= 0 && hotCommand + 1 < size) {
				hotCommand++;
			} else {
				boolean fromNormal = hotCommand < 0;
				hotCommand = fromNormal && size > 0 ? 0 : -1;
				if (hotCommand < 0 && !players.isEmpty()) dmTarget = players.get(0);
			}
		}

		/** What C has selected, for the action bar. */
		Component targetLabel() {
			if (dmTarget != null) return Component.translatable("voiceinject.dm.target", dmTarget);
			return hotCommand < 0 ? Component.translatable("voiceinject.hot.normal") : Component.literal(HotCommands.display(selectedCommand()));
		}

		/** Records a DM; a new incoming one shows the DM panel for a few seconds. */
		void onDirectMessage(String player, boolean incoming, String text) {
			dms.add(player, incoming, text, System.currentTimeMillis());
		}

		/** Opens a conversation's replies to recordings, as if chosen with C. */
		void replyTo(String player) {
			hotCommand = -1;
			dmTarget = player;
		}

		/** Shows a hint and returns true when a command still has {reply} because no one has messaged yet. */
		private static boolean missingReply(Minecraft client, String command) {
			if (!command.contains("{reply}")) return false;
			client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.dm.no_reply"), false);
			return true;
		}

		private String selectedCommand() {
			if (dmTarget != null) return HotCommands.fill(config.dmReplyCommand, Map.of("player", dmTarget));
			return hotCommand >= 0 && hotCommand < config.hotCommands().size() ? config.hotCommands().get(hotCommand) : "";
		}

		/**
		 * What a prediction sends: a macro's command when the prediction is exactly its phrase, otherwise the speech
		 * with replacements applied, inside the selected hot command. Empty when the Speech sends setting blocks it.
		 */
		private List<String> messagesFor(String command, String prediction) {
			String macro = VoiceShortcuts.macro(prediction, config.macros, config.replacements);
			if (macro != null) return List.of(macro);
			if (config.speechOutput == SpeechOutput.MACROS_ONLY || config.speechOutput == SpeechOutput.NO_OPEN_CHAT && command.isBlank()) return List.of();
			return HotCommands.forSpeechAll(command, VoiceShortcuts.replace(prediction, config.replacements));
		}

		/** The selected command with {pos} (block position as x y z) and {reply} (last player who messaged you) filled in. */
		private String filledCommand() {
			Map<String, String> values = new java.util.HashMap<>();
			values.put("reply", dms.lastSender);
			var player = Minecraft.getInstance().player;
			if (player != null) values.put("pos", player.blockPosition().getX() + " " + player.blockPosition().getY() + " " + player.blockPosition().getZ());
			return HotCommands.fill(selectedCommand(), values);
		}

		/**
		 * Sends the selected hot command as saved, if nothing else is in progress. Returns false when it was not
		 * sent; one with {text} only shows a hint, since it needs a recording.
		 */
		private boolean sendSelected(Minecraft client) {
			if (microphone.isRecording() || !pending.isEmpty() || awaitedTranscription == transcription) return false;
			if (selectedCommand().contains("{text}")) {
				client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.hot.record"), false);
				return false;
			}
			if (missingReply(client, filledCommand())) return true;
			if (chat.sendAll(client, HotCommands.split(filledCommand()))) client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.hot.sent"), false);
			return true;
		}

		/** Opens the download consent screen if the selected model is missing; returns whether it did. */
		boolean offerDownload(Minecraft client, Screen accepted, Screen declined) {
			if (!config.speechEnabled || !speechToText.needsConsent(config.speechModel)) return false;
			client.gui.setScreen(new ModelConsentScreen(accepted, declined, config.speechModel, speechToText));
			return true;
		}

		private void startRecording(Minecraft client) {
			if (!config.speechEnabled) {
				client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.speech.disabled", Keybinds.openConfig.getTranslatedKeyMessage()), false);
				drainClicks();
				return;
			}
			if (offerDownload(client, null, null)) {
				drainClicks();
				return;
			}
			SpeechToText.Recognition started = speechToText.begin();
			if (microphone.start(started)) {
				recognition = started;
				// A new recording supersedes any transcription still loading or running.
				transcription++;
				client.gui.hud.setOverlayMessage(Component.empty(), false);
			} else {
				started.cancel();
				microphone.warmUp();
				showStatus(client, Component.translatable("voiceinject.mic_not_ready"));
			}
		}

		private void tickHold(Minecraft client) {
			boolean down = Keybinds.record.isDown() && client.gui.screen() == null && !recordBlocked;
			if (down && !holdWasDown) {
				startRecording(client);
			} else if (!down && holdWasDown && microphone.isRecording()) {
				finishSession(client);
			}
			holdWasDown = down;
		}

		private void tickTap(Minecraft client) {
			while (Keybinds.record.consumeClick()) {
				if (client.gui.screen() != null) {
					continue;
				}
				if (!pending.isEmpty()) {
					List<String> messages = selected < pending.size() ? messagesFor(filledCommand(), pending.get(selected)) : List.of();
					// A blocked prediction confirms like Discard: nothing is sent.
					if (!messages.isEmpty() && (missingReply(client, filledCommand()) || !chat.sendAll(client, messages))) {
						drainClicks();
						return;
					}
					pending = List.of();
					announcedSelection = -1;
					client.gui.hud.setOverlayMessage(Component.empty(), false);
					drainClicks();
					return;
				} else if (microphone.isRecording()) {
					finishSession(client);
					drainClicks();
					return;
				} else {
					startRecording(client);
				}
			}
		}

		/** The prediction being reviewed, one command per line, or null when there is none. */
		Component preview() {
			if (pending.isEmpty()) return null;
			List<String> messages = selected < pending.size() ? messagesFor(filledCommand(), pending.get(selected)) : List.of();
			if (messages.stream().anyMatch(message -> message.trim().length() > 256)) {
				return Component.translatable("voiceinject.hot.preview_too_long");
			}
			Component option = selected == pending.size() ? Component.translatable("voiceinject.discard")
					: messages.isEmpty() ? Component.translatable("voiceinject.output.blocked") : Component.literal(String.join("\n", messages));
			return Component.translatable("voiceinject.preview",
					selected + 1, pending.size() + 1,
					option,
					Keybinds.cycleAlternative.getTranslatedKeyMessage(),
					Keybinds.record.getTranslatedKeyMessage());
		}

		/** The HUD draws the preview itself; this only copies the first prediction of a recording to chat. */
		private void showPreview(Minecraft client) {
			if (announcedSelection != selected) {
				// Only the first prediction goes to chat; the HUD shows the current one, and cycling would flood chat.
				if (announcedSelection < 0) client.player.sendSystemMessage(preview());
				announcedSelection = selected;
			}
		}

		/**
		 * Draws up to three recent conversations at the right edge, each with its unread count and last two
		 * messages. In Auto mode it shows for ten seconds after a DM, and while replies go to a conversation.
		 */
		void renderDirectMessages(GuiGraphicsExtractor graphics, Minecraft client) {
			if (config.dmPanel == DmPanel.OFF || client.player == null || client.gui.hud.isHidden() || client.gui.screen() instanceof DmScreen) return;
			List<DirectMessages.Conversation> shown = dms.recent().stream().limit(3).toList();
			if (shown.isEmpty()) return;
			boolean recent = System.currentTimeMillis() - shown.get(0).lastActivity < 10_000;
			if (config.dmPanel == DmPanel.AUTO && !recent && dmTarget == null) return;
			int width = 160, x = graphics.guiWidth() - width - 4, line = client.font.lineHeight + 1;
			int boxHeight = 3 * line + 6;
			int y = graphics.guiHeight() / 2 - shown.size() * (boxHeight + 4) / 2;
			int backdrop = client.options.getBackgroundColor(0x80000000);
			for (DirectMessages.Conversation conversation : shown) {
				boolean target = conversation.player.equalsIgnoreCase(dmTarget);
				if (target) graphics.fill(x - 1, y - 1, x + width + 1, y + boxHeight + 1, 0xFFFFFF55);
				graphics.fill(x, y, x + width, y + boxHeight, backdrop | 0x40000000);
				String header = conversation.player + (conversation.unread > 0 ? " (" + conversation.unread + ")" : "");
				graphics.text(client.font, header, x + 4, y + 3, 0xFFFFFF55);
				List<DirectMessages.Message> last = new ArrayList<>(conversation.messages).reversed().stream().limit(2).toList().reversed();
				int row = y + 3 + line;
				for (DirectMessages.Message message : last) {
					String text = (message.incoming() ? "" : "> ") + message.text();
					graphics.text(client.font, client.font.plainSubstrByWidth(text, width - 8), x + 4, row, message.incoming() ? 0xFFFFFFFF : 0xFFAAAAAA);
					row += line;
				}
				y += boxHeight + 4;
			}
		}

		/** Draws the preview wrapped to the screen, its last line just above the action bar. */
		void renderPreview(GuiGraphicsExtractor graphics, Minecraft client) {
			Component preview = preview();
			int color = 0xFFFFFFFF;
			if (preview == null && recognition != null && !recognition.partial().isEmpty()) {
				preview = Component.literal(recognition.partial());
				color = 0xFFBBBBBB;
			}
			if (preview == null || client.player == null || client.gui.hud.isHidden()) return;
			List<net.minecraft.util.FormattedCharSequence> lines = client.font.split(preview, Math.max(100, graphics.guiWidth() - 40));
			int y = graphics.guiHeight() - 76 - lines.size() * (client.font.lineHeight + 1);
			// Chat's default backdrop, or the player's Text Background Opacity when set to Everywhere.
			int backdrop = client.options.getBackgroundColor(0x80000000);
			for (net.minecraft.util.FormattedCharSequence line : lines) {
				int half = client.font.width(line) / 2, center = graphics.guiWidth() / 2;
				if (backdrop != 0) graphics.fill(center - half - 2, y - 1, center + half + 2, y + client.font.lineHeight, backdrop);
				graphics.centeredText(client.font, line, center, y, color);
				y += client.font.lineHeight + 1;
			}
		}

		private void finishSession(Minecraft client) {
			CompletableFuture<MicrophoneCapture.AudioClip> captured = microphone.stop();
			SpeechToText.Recognition finishing = recognition;
			recognition = null;
			int requestSession = session;
			int requestTranscription = ++transcription;
			awaitedTranscription = requestTranscription;
			boolean preview = config.mode == RecordingMode.TAP;
			String command = filledCommand();
			client.gui.hud.setOverlayMessage(Component.translatable("voiceinject.transcribing"), false);
			// stop() has joined the microphone thread, so every captured chunk is queued ahead of finish().
			captured.thenCompose(clip -> finishing == null ? CompletableFuture.completedFuture(List.<String>of()) : finishing.finish()).whenComplete((text, error) -> client.execute(() -> {
				if (requestSession != session || requestTranscription != transcription || client.player == null) return;
				awaitedTranscription = -1;
				drainClicks();
				microphone.discard();
				if (error != null) {
					Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
							? error.getCause() : error;
					if (cause instanceof SpeechToText.ModelUnavailableException unavailable) {
						if (unavailable.downloading) {
							showStatus(client, Component.translatable("voiceinject.model_downloading",
									modelName(unavailable.speechModel), unavailable.speechModel.downloadSize()));
						} else if (client.gui.screen() == null) {
							offerDownload(client, null, null);
						}
						return;
					}
					LOGGER.error("Speech-to-text failed", error);
					showStatus(client, Component.translatable("voiceinject.failed"));
					return;
				}
				if (text.isEmpty()) {
					showStatus(client, Component.translatable("voiceinject.no_speech"));
				} else if (preview) {
					pending = text;
					selected = 0;
					announcedSelection = -1;
					client.gui.hud.setOverlayMessage(Component.empty(), false);
					showPreview(client);
				} else {
					List<String> messages = messagesFor(command, text.get(0));
					if (messages.isEmpty()) showStatus(client, Component.translatable("voiceinject.output.blocked"));
					else {
						if (!missingReply(client, command)) chat.sendAll(client, messages);
						client.gui.hud.setOverlayMessage(Component.empty(), false);
					}
				}
			}));
		}

		static void showStatus(Minecraft client, Component message) {
			client.gui.hud.setOverlayMessage(message, false);
			if (client.player != null) client.player.sendSystemMessage(message);
		}

		private static void drainClicks() {
			while (Keybinds.cycleHotCommand.consumeClick()) {}
			while (Keybinds.sendHotCommand.consumeClick()) {}
			while (Keybinds.cycleProfile.consumeClick()) {}
			while (Keybinds.openDms != null && Keybinds.openDms.consumeClick()) {}
			while (Keybinds.cycleAlternative.consumeClick()) {
			}
			while (Keybinds.record.consumeClick()) {
				// drop buffered presses while a send is in flight or the player is missing
			}
			while (Keybinds.openConfig.consumeClick()) {
			}
		}
	}
}
