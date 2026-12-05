package dev.artmap.pen;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;
import com.terraformersmc.modmenu.api.UpdateChannel;
import com.terraformersmc.modmenu.api.UpdateChecker;
import com.terraformersmc.modmenu.api.UpdateInfo;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.SemanticVersion;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class PenReleaseChecker implements UpdateChecker {
    private static final String PROJECT = "gasada-dev/Minecraft-wacom-integration";
    private static final String RELEASES = "https://github.com/" + PROJECT + "/releases";
    private static final HttpRequest REQUEST = HttpRequest.newBuilder(
                    URI.create("https://api.github.com/repos/" + PROJECT + "/releases?per_page=20"))
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "ArtMap-Pen-Absolute-ModMenu")
            .timeout(Duration.ofSeconds(5)).build();
    private static final Pattern TAG = Pattern.compile("v?([0-9]+(?:\\.[0-9]+){1,2}(?:-[a-zA-Z0-9.\\-]+)?)");
    private static final Gson GSON = new Gson();

    @Override
    public UpdateInfo checkForUpdates() {
        var loader = FabricLoader.getInstance();
        var mod = loader.getModContainer("artmap_pen").orElse(null);
        var game = loader.getModContainer("minecraft").orElse(null);
        if (mod == null || game == null || !(mod.getMetadata().getVersion() instanceof SemanticVersion installed)) {
            return null;
        }
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var response = client.send(REQUEST, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? findUpdate(response.body(), installed,
                    game.getMetadata().getVersion().getFriendlyString(), UpdateChannel.getUserPreference()) : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | JsonParseException e) {
            ArtMapPenClient.LOGGER.debug("Could not check ArtMap Pen releases", e);
        }
        return null;
    }

    static UpdateInfo findUpdate(String json, SemanticVersion installed, String minecraft, UpdateChannel preference) {
        Release[] releases = GSON.fromJson(json, Release[].class);
        if (releases == null) return null;
        Pattern compatible = Pattern.compile("\\bFabric mod for Minecraft Java\\s+" + Pattern.quote(minecraft)
                + "(?![a-zA-Z0-9_.\\-])");
        ReleaseUpdate latest = null;
        for (Release release : releases) {
            if (release == null || release.draft || release.tag == null || release.body == null
                    || release.assets == null || !compatible.matcher(release.body).find()) continue;
            var tag = TAG.matcher(release.tag);
            if (!tag.matches()) continue;
            String version = tag.group(1);
            UpdateChannel channel = channel(version, release.prerelease);
            if (channel.ordinal() < preference.ordinal()) continue;
            try {
                Version candidate = SemanticVersion.parse(version);
                if (candidate.compareTo(installed) <= 0 || (latest != null && candidate.compareTo(latest.version) <= 0)) {
                    continue;
                }
                String jar = "artmap-pen-absolute-" + version + ".jar";
                if (release.assets.stream().anyMatch(asset -> asset != null && jar.equals(asset.name))) {
                    latest = new ReleaseUpdate(candidate, release.tag, channel);
                }
            } catch (VersionParsingException ignored) {
                // Ignore tags that are not valid Fabric versions.
            }
        }
        return latest;
    }

    private static UpdateChannel channel(String version, boolean prerelease) {
        if (!prerelease && !version.contains("-")) return UpdateChannel.RELEASE;
        return version.toLowerCase(Locale.ROOT).contains("-alpha") ? UpdateChannel.ALPHA : UpdateChannel.BETA;
    }

    private record Release(@SerializedName("tag_name") String tag, String body,
                           boolean draft, boolean prerelease, List<Asset> assets) {}
    private record Asset(String name) {}

    private record ReleaseUpdate(Version version, String tag, UpdateChannel channel) implements UpdateInfo {
        @Override public boolean isUpdateAvailable() { return true; }
        @Override public String getDownloadLink() { return RELEASES + "/tag/" + tag; }
        @Override public UpdateChannel getUpdateChannel() { return channel; }
        @Override public Component getUpdateMessage() {
            return Component.translatable("artmap_pen.modmenu.update_available", version.getFriendlyString());
        }
    }
}
