package org.mtr.mod.announcement;

import org.mtr.mod.route.RouteAssetHash;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Keeps announcement clips on disk, on the server so that nothing is paid for twice and on the client so that nothing is downloaded twice.
 * A clip is named after what was said and how, so it never changes.
 */
public final class AnnouncementClipStore {

	private final Path root;
	private final long maxBytes;

	private static final String EXTENSION = ".bin";

	public AnnouncementClipStore(Path root, long maxBytes) {
		this.root = root;
		this.maxBytes = maxBytes;
	}

	@Nullable
	public byte[] get(String hash) {
		if (!RouteAssetHash.isValid(hash)) {
			return null;
		}
		final Path path = getPath(hash);
		final byte[] bytes;
		try {
			bytes = Files.readAllBytes(path);
		} catch (IOException e) {
			return null;
		}
		try {
			// Used clips are kept longest
			Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
		} catch (IOException ignored) {
			// It may be deleted a little earlier
		}
		return bytes;
	}

	public void put(String hash, byte[] bytes) throws IOException {
		final Path path = getPath(RouteAssetHash.requireValid(hash));
		Files.createDirectories(path.getParent());
		final Path temporaryPath = Files.createTempFile(path.getParent(), hash.substring(0, 8), ".new");
		Files.write(temporaryPath, bytes);
		Files.move(temporaryPath, path, StandardCopyOption.REPLACE_EXISTING);
	}

	/**
	 * Deletes the clips that were not used for the longest time if there are too many.
	 */
	public void prune() throws IOException {
		final List<Clip> clips = list();
		long totalBytes = clips.stream().mapToLong(clip -> clip.bytes).sum();
		clips.sort(Comparator.comparingLong(clip -> clip.lastUsedMillis));
		for (final Clip clip : clips) {
			if (totalBytes <= maxBytes) {
				break;
			}
			Files.deleteIfExists(clip.path);
			totalBytes -= clip.bytes;
		}
	}

	public void clear() throws IOException {
		for (final Clip clip : list()) {
			Files.deleteIfExists(clip.path);
		}
	}

	public List<Clip> list() throws IOException {
		if (!Files.isDirectory(root)) {
			return new ArrayList<>();
		}
		final List<Path> paths;
		try (final Stream<Path> stream = Files.walk(root, 2)) {
			paths = stream.filter(path -> path.getFileName().toString().endsWith(EXTENSION)).collect(Collectors.toList());
		}
		final List<Clip> clips = new ArrayList<>();
		for (final Path path : paths) {
			try {
				clips.add(new Clip(path, Files.size(path), Files.getLastModifiedTime(path).toMillis()));
			} catch (NoSuchFileException ignored) {
				// Deleted in the meantime
			}
		}
		return clips;
	}

	private Path getPath(String hash) {
		return root.resolve(hash.substring(0, 2)).resolve(hash + EXTENSION);
	}

	public static final class Clip {

		public final long bytes;
		private final Path path;
		private final long lastUsedMillis;

		private Clip(Path path, long bytes, long lastUsedMillis) {
			this.path = path;
			this.bytes = bytes;
			this.lastUsedMillis = lastUsedMillis;
		}
	}
}
