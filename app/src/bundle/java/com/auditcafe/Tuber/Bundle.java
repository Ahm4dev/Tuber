package com.auditcafe.Tuber;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Runs while the app is built: turns the uBlock files in app/blocker into what the app reads, so that
 * no phone has to do it the first time the app is opened.
 */
final class Bundle {
    public static void main(String[] args) throws Exception {
        Path from = Path.of(args[0]);
        Path to = Files.createDirectories(Path.of(args[1], "blocker"));
        StringBuilder scripts = new StringBuilder();
        for (String path : Rules.scripts()) scripts.append(Files.readString(from.resolve(path))).append('\n');
        Files.writeString(to.resolve("scripts.js"), Rules.forYouTube(scripts.toString()));
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                Files.newOutputStream(to.resolve("rules.bin"))))) {
            Rules.compile(path -> Files.readString(from.resolve(path))).write(out);
        }
    }
}
