package odmkit.core.workspace;

/** What a previous scan learned about a file. */
public record FileStat(long size, long mtimeMs, String hash, String encoding, boolean lossy) {}
