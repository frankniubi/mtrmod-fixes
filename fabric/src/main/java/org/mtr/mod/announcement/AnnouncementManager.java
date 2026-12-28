package org.mtr.mod.announcement;

import org.mtr.core.data.Data;
import org.mtr.core.data.Platform;
import org.mtr.core.data.Route;
import org.mtr.core.data.Station;
import org.mtr.libraries.com.google.gson.JsonArray;
import org.mtr.mapping.holder.MinecraftServer;
import org.mtr.mapping.holder.ServerPlayerEntity;
import org.mtr.mapping.holder.World;
import org.mtr.mapping.mapper.PersistenceStateExtension;
import org.mtr.mod.Init;
import org.mtr.mod.data.PersistentStateData;
import org.mtr.mod.packet.PacketAnnouncement;
import org.mtr.mod.packet.PacketAnnouncementClip;
import org.mtr.mod.route.RouteAssetHash;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Decides on the server what passengers see and hear before the next stop. Players only say where they are riding, so nobody can have other texts spoken, and
 * every text is only sent to a paid service once.
 */
public final class AnnouncementManager implements AutoCloseable {

	private volatile AnnouncementSettings settings;
	private LocalDate charactersDate = LocalDate.now();
	private int charactersToday;

	private final Path settingsPath;
	private final AnnouncementClipStore clipStore;
	private final DataReader dataReader;
	private final SpeechServiceClient speechServiceClient = new SpeechServiceClient();
	private final ExecutorService executorService;
	private final Map<String, CompletableFuture<Clip>> pendingClips = new ConcurrentHashMap<>();
	private final Map<String, Long> pausedServices = new ConcurrentHashMap<>();
	private final Deque<String> problems = new ArrayDeque<>();
	private final Map<UUID, Long> nextRequestMillis = new HashMap<>();

	private static final int THREADS = 3;
	private static final int REQUEST_INTERVAL_MILLIS = 500;
	private static final int PAUSE_AFTER_FAILURE_MILLIS = 60000;
	private static final int MAX_PROBLEMS = 10;
	private static final int MAX_STATIONS = 30;
	private static final long MAX_STORED_BYTES = 1L << 30;
	private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

	/**
	 * @param dataReader reads the transport data of every world
	 */
	public AnnouncementManager(Path settingsPath, Path clipsPath, DataReader dataReader) throws IOException {
		this.settingsPath = settingsPath;
		this.dataReader = dataReader;
		clipStore = new AnnouncementClipStore(clipsPath, MAX_STORED_BYTES);
		if (Files.exists(settingsPath)) {
			settings = AnnouncementSettings.load(settingsPath);
		} else {
			settings = AnnouncementSettings.createDefault();
			settings.save(settingsPath);
			Init.LOGGER.info("Created {}; it contains the password of the announcement page", settingsPath);
		}
		executorService = Executors.newFixedThreadPool(THREADS, runnable -> {
			final Thread thread = new Thread(runnable, "MTR Announcements");
			thread.setDaemon(true);
			return thread;
		});
		executorService.execute(() -> {
			try {
				clipStore.prune();
			} catch (IOException e) {
				Init.LOGGER.error("Unable to delete old announcement clips", e);
			}
		});
	}

	public AnnouncementSettings getSettings() {
		return settings;
	}

	public void updateSettings(AnnouncementSettings newSettings) throws IOException {
		newSettings.save(settingsPath);
		settings = newSettings;
		pausedServices.clear();
	}

	/**
	 * Tells a player's game that this server makes the announcements.
	 */
	public void onPlayerJoin(ServerPlayerEntity serverPlayerEntity) {
		Init.REGISTRY.sendPacketToClient(serverPlayerEntity, PacketAnnouncement.supported());
	}

	public void onPlayerDisconnect(UUID uuid) {
		nextRequestMillis.remove(uuid);
	}

	/**
	 * @param includeVoice whether the player turned on spoken announcements
	 */
	public void announce(MinecraftServer minecraftServer, ServerPlayerEntity serverPlayerEntity, long requestId, long routeId, long throughRouteId, long stationId, long platformId, boolean includeVoice) {
		final long currentMillis = System.currentTimeMillis();
		if (nextRequestMillis.getOrDefault(serverPlayerEntity.getUuid(), 0L) > currentMillis) {
			return;
		}
		nextRequestMillis.put(serverPlayerEntity.getUuid(), currentMillis + REQUEST_INTERVAL_MILLIS);

		final World world = serverPlayerEntity.getEntityWorld();
		if (((PersistentStateData) PersistenceStateExtension.register(serverPlayerEntity.getServerWorld(), PersistentStateData::new, Init.MOD_ID)).getRouteIdHasDisabledAnnouncements(routeId)) {
			return;
		}

		Init.runWithSimulator(world, simulator -> {
			final AnnouncementFacts facts = AnnouncementFacts.read(simulator, routeId, throughRouteId, stationId, platformId);
			if (facts != null) {
				minecraftServer.execute(() -> announce(minecraftServer, serverPlayerEntity, requestId, facts, includeVoice));
			}
		});
	}

	public void sendClip(ServerPlayerEntity serverPlayerEntity, String hash) {
		executorService.execute(() -> {
			final byte[] bytes = clipStore.get(hash);
			if (bytes != null) {
				Init.REGISTRY.sendPacketToClient(serverPlayerEntity, new PacketAnnouncementClip(hash, bytes));
			}
		});
	}

	private void announce(MinecraftServer minecraftServer, ServerPlayerEntity serverPlayerEntity, long requestId, AnnouncementFacts facts, boolean includeVoice) {
		final AnnouncementSettings settings = this.settings;
		final List<AnnouncementFacts.Message> messages = facts.getMessages(settings.chat);
		if (settings.chat.enabled && !messages.isEmpty()) {
			Init.REGISTRY.sendPacketToClient(serverPlayerEntity, PacketAnnouncement.messages(requestId, messages));
		}

		if (includeVoice && settings.voice.enabled) {
			final List<AnnouncementSettings.Segment> segments = settings.getUsableSegments();
			if (segments.isEmpty()) {
				// No service is set up yet, so the player's own computer reads the messages
				Init.REGISTRY.sendPacketToClient(serverPlayerEntity, PacketAnnouncement.narration(requestId, messages.stream().map(message -> message.text).collect(Collectors.joining(" "))));
			} else {
				final Map<String, String> values = facts.getSpokenValues(settings.voice.maxLines);
				final List<CompletableFuture<Clip>> clipFutures = segments.stream().map(segment -> getClip(settings, segment, getSpokenText(settings, segment, values, facts.isTerminus), false).exceptionally(e -> null)).collect(Collectors.toList());
				CompletableFuture.allOf(clipFutures.toArray(new CompletableFuture[0])).thenRun(() -> {
					final List<Clip> clips = clipFutures.stream().map(CompletableFuture::join).filter(clip -> clip != null && clip.millis > 0).collect(Collectors.toList());
					if (!clips.isEmpty()) {
						minecraftServer.execute(() -> Init.REGISTRY.sendPacketToClient(serverPlayerEntity, PacketAnnouncement.voice(requestId, settings.voice.gapMillis, clips)));
					}
				});
			}
		}
	}

	/**
	 * Lets the announcement page play what it has not saved yet.
	 */
	public CompletableFuture<SpeechAudio> preview(AnnouncementSettings settings, AnnouncementSettings.Segment segment, long stationId, boolean isTerminus) {
		return readExample(stationId).thenCompose(example -> {
			if (example == null) {
				return failed(new IOException("请先选择一个车站"));
			}
			final String text = getSpokenText(settings, segment, example.getSpokenValues(settings.voice.maxLines), isTerminus);
			return text.isEmpty() ? failed(new IOException("这个车站没有可以播报的内容")) : getClip(settings, segment, text, true);
		}).thenApply(clip -> {
			try {
				return SpeechAudio.decode(clipStore.get(clip.hash));
			} catch (IOException | RuntimeException e) {
				throw new IllegalStateException("声音无法播放", e);
			}
		});
	}

	public CompletableFuture<PreviewTexts> previewTexts(AnnouncementSettings settings, long stationId, boolean isTerminus) {
		return readExample(stationId).thenApply(example -> {
			final PreviewTexts previewTexts = new PreviewTexts();
			if (example != null) {
				final AnnouncementFacts facts = example.withTerminus(isTerminus);
				settings.voice.segments.forEach(segment -> previewTexts.spokenTexts.add(getSpokenText(settings, segment, facts.getSpokenValues(settings.voice.maxLines), isTerminus)));
				previewTexts.messages.addAll(facts.getMessages(settings.chat));
			}
			return previewTexts;
		});
	}

	/**
	 * @return stations whose names contain the text, those with the most lines first
	 */
	public CompletableFuture<List<StationOption>> findStations(String text) {
		final String query = text.trim().toLowerCase(Locale.ENGLISH);
		return dataReader.read(data -> {
			final List<StationOption> stationOptions = new ArrayList<>();
			data.stations.forEach(station -> {
				if (station.getName().toLowerCase(Locale.ENGLISH).contains(query)) {
					final int lineCount = (int) station.savedRails.stream().flatMap(platform -> platform.routes.stream()).map(Route::getColor).distinct().count();
					if (lineCount > 0) {
						stationOptions.add(new StationOption(station.getId(), station.getName().replace('|', ' '), lineCount));
					}
				}
			});
			return stationOptions;
		}).thenApply(stationOptions -> stationOptions.stream()
				.flatMap(List::stream)
				.sorted(Comparator.<StationOption>comparingInt(stationOption -> -stationOption.lineCount).thenComparing(stationOption -> stationOption.name))
				.limit(MAX_STATIONS)
				.collect(Collectors.toList())
		);
	}

	public synchronized List<String> getProblems() {
		return new ArrayList<>(problems);
	}

	public synchronized int getCharactersToday() {
		return charactersDate.equals(LocalDate.now()) ? charactersToday : 0;
	}

	public List<AnnouncementClipStore.Clip> getClips() throws IOException {
		return clipStore.list();
	}

	public void clearClips() throws IOException {
		clipStore.clear();
	}

	@Override
	public void close() {
		executorService.shutdownNow();
	}

	private CompletableFuture<Clip> getClip(AnnouncementSettings settings, AnnouncementSettings.Segment segment, String text, boolean isPreview) {
		final AnnouncementSettings.Service service = settings.findService(segment.service);
		if (text.isEmpty() || service == null) {
			return CompletableFuture.completedFuture(null);
		}
		final String hash = getHash(service, segment, text);
		// Passengers of the same train ask at the same time
		final CompletableFuture<Clip> clipFuture = pendingClips.computeIfAbsent(hash, key -> CompletableFuture.supplyAsync(() -> createClip(settings, service, segment, text, hash, isPreview), executorService));
		clipFuture.whenComplete((clip, e) -> pendingClips.remove(hash, clipFuture));
		return clipFuture;
	}

	private Clip createClip(AnnouncementSettings settings, AnnouncementSettings.Service service, AnnouncementSettings.Segment segment, String text, String hash, boolean isPreview) {
		final byte[] storedBytes = clipStore.get(hash);
		if (storedBytes != null) {
			return new Clip(hash, SpeechAudio.getEncodedMillis(storedBytes));
		}
		if (!isPreview && pausedServices.getOrDefault(service.id, 0L) > System.currentTimeMillis()) {
			throw new IllegalStateException(service.name + " failed a moment ago");
		}
		if (!countCharacters(text.length(), settings.voice.dailyCharacters)) {
			throw new IllegalStateException("今天的合成字数已达上限");
		}
		try {
			final byte[] bytes = speechServiceClient.synthesize(service, segment, text).encode();
			clipStore.put(hash, bytes);
			return new Clip(hash, SpeechAudio.getEncodedMillis(bytes));
		} catch (IOException | RuntimeException e) {
			final String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			if (!isPreview) {
				pausedServices.put(service.id, System.currentTimeMillis() + PAUSE_AFTER_FAILURE_MILLIS);
				addProblem(service.name + "：" + reason);
			}
			Init.LOGGER.warn("Unable to create the announcement \"{}\" with {}: {}", text, service.name, reason);
			throw new IllegalStateException(reason, e);
		}
	}

	private synchronized boolean countCharacters(int characters, int maxCharacters) {
		final LocalDate today = LocalDate.now();
		if (!charactersDate.equals(today)) {
			charactersDate = today;
			charactersToday = 0;
		}
		if (maxCharacters > 0 && charactersToday + characters > maxCharacters) {
			return false;
		}
		charactersToday += characters;
		return true;
	}

	private synchronized void addProblem(String problem) {
		problems.addFirst(TIME_FORMATTER.format(LocalTime.now()) + " " + problem);
		while (problems.size() > MAX_PROBLEMS) {
			problems.removeLast();
		}
	}

	private static String getSpokenText(AnnouncementSettings settings, AnnouncementSettings.Segment segment, Map<String, String> values, boolean isTerminus) {
		String text = AnnouncementTemplate.render(isTerminus && !segment.terminusTemplate.isEmpty() ? segment.terminusTemplate : segment.template, values);
		for (final String line : settings.voice.replacements.split("\n")) {
			final int separator = line.indexOf('=');
			if (separator > 0) {
				text = text.replace(line.substring(0, separator).trim(), line.substring(separator + 1).trim());
			}
		}
		return text;
	}

	/**
	 * Everything that changes the sound, but not the key.
	 */
	private static String getHash(AnnouncementSettings.Service service, AnnouncementSettings.Segment segment, String text) {
		final JsonArray jsonArray = new JsonArray();
		for (final String part : new String[]{"1", service.type, service.url, service.model, service.method, service.headers, service.body, service.resultPath, segment.voice, segment.instruction, String.valueOf(segment.speed), text}) {
			jsonArray.add(part);
		}
		return RouteAssetHash.sha256(jsonArray.toString().getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * What a train would announce before a station, or {@code null} if no train stops there.
	 */
	private CompletableFuture<AnnouncementFacts> readExample(long stationId) {
		return dataReader.read(data -> readExample(data, stationId)).thenApply(examples -> examples.stream().filter(Objects::nonNull).findFirst().orElse(null));
	}

	@Nullable
	private static AnnouncementFacts readExample(Data data, long stationId) {
		final Station station = data.stationIdMap.get(stationId);
		if (station != null) {
			for (final Platform platform : station.savedRails) {
				for (final Route route : platform.routes) {
					if (!route.getHidden() && !route.getName().isEmpty()) {
						return AnnouncementFacts.read(data, route.getId(), 0, stationId, platform.getId());
					}
				}
			}
		}
		return null;
	}

	private static <T> CompletableFuture<T> failed(Exception e) {
		final CompletableFuture<T> completableFuture = new CompletableFuture<>();
		completableFuture.completeExceptionally(e);
		return completableFuture;
	}

	public interface DataReader {

		/**
		 * @return the result of the function for every world
		 */
		<T> CompletableFuture<List<T>> read(Function<Data, T> function);
	}

	public static final class PreviewTexts {

		/**
		 * One for each of {@link AnnouncementSettings.Voice#segments}.
		 */
		public final List<String> spokenTexts = new ArrayList<>();
		public final List<AnnouncementFacts.Message> messages = new ArrayList<>();
	}

	public static final class Clip {

		public final String hash;
		public final long millis;

		public Clip(String hash, long millis) {
			this.hash = hash;
			this.millis = millis;
		}
	}

	public static final class StationOption {

		public final long id;
		public final String name;
		public final int lineCount;

		private StationOption(long id, String name, int lineCount) {
			this.id = id;
			this.name = name;
			this.lineCount = lineCount;
		}
	}
}
