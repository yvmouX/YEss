package cn.yvmou.yess.core;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 读取打包时写入 JAR 的 {@code META-INF/ylib-version.properties} 溯源信息。
 */
public record YLibProvenance(
        @NotNull String repository,
        @NotNull String version,
        @NotNull String branch,
        @NotNull String commit,
        @NotNull String commitShort,
        @NotNull String patches
) {

    private static final String RESOURCE_PATH = "META-INF/ylib-version.properties";

    @NotNull
    public static YLibProvenance load(@NotNull ClassLoader classLoader) {
        Properties props = new Properties();
        try (InputStream in = classLoader.getResourceAsStream(RESOURCE_PATH)) {
            if (in != null) {
                try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    props.load(reader);
                }
            }
        } catch (IOException ignored) {
        }
        return new YLibProvenance(
                props.getProperty("ylib.repository", "https://github.com/yvmouX/YLib"),
                props.getProperty("ylib.version", "unknown"),
                props.getProperty("ylib.branch", "unknown"),
                props.getProperty("ylib.commit", "unknown"),
                props.getProperty("ylib.commit.short", "unknown"),
                props.getProperty("ylib.patches", "none")
        );
    }

    @NotNull
    public String compactSummary() {
        return version + "@" + commitShort;
    }
}
