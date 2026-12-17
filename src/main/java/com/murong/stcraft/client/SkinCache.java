package com.murong.stcraft.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.network.SetSkinPayload;
import com.murong.stcraft.network.SkinRequestPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.InputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Stream;

public final class SkinCache {
    private SkinCache() {}

    //public static final Path DIR = FMLPaths.CONFIGDIR.get().resolve("stcraft").resolve("skins");
    public static final Path DIR = FMLPaths.GAMEDIR.get().resolve("stcraft-skins");

    /** Скины, скачанные с сервера (в список выбора не попадают). */
    private static final Path CACHE = DIR.resolve("cache");

    private static final Map<String, ResourceLocation> READY = new HashMap<>();
    private static final Set<String> TRIED = new HashSet<>();
    private static final Set<String> REQUESTED = new HashSet<>();

    public static boolean isHashed(String name)
    {
        return SetSkinPayload.HASHED.matcher(name).matches();
    }

    /** Название для показа: имя файла без .png. */
    public static String displayName(String file) {
        return file.toLowerCase(Locale.ROOT).endsWith(".png") ? file.substring(0, file.length() - 4) : file;
    }

    /** Ищет в своей папке файл, чьё содержимое совпадает с серверным "<sha1>.png". Или null. */
    public static String findLocal(String hashed) {
        for (String file : list()) {
            try {
                Path p = DIR.resolve(file);
                if (Files.size(p) <= SetSkinPayload.MAX_SKIN_BYTES && hashName(Files.readAllBytes(p)).equals(hashed)) {
                    return file;
                }
            } catch (Exception e) {
                STCraft.LOGGER.warn("Cannot read skin '{}': {}", file, e.toString());
            }
        }
        return null;
    }

    private static String hashName(byte[] data) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data)) + ".png";
    }

    public static ResourceLocation get(String name, ResourceLocation fallback) {
        if (name.isEmpty()) return fallback;
        ResourceLocation r = READY.get(name);
        if (r != null) return r;
        if (TRIED.add(name)) {
            if (!isHashed(name)) {
                load(DIR.resolve(name), DIR, name);            // старые миры: файл из своей папки по имени
            } else if (!load(CACHE.resolve(name), CACHE, name) && REQUESTED.add(name)) {
                PacketDistributor.sendToServer(new SkinRequestPayload(name)); // нет в кэше: просим у сервера
            }
        }
        return READY.getOrDefault(name, fallback);
    }

    /** Пришли байты скина от сервера. */
    public static void receive(String name, byte[] data) {
        if (!isHashed(name) || data.length == 0 || data.length > SetSkinPayload.MAX_SKIN_BYTES) return;
        try {
            String sum = hashName(data);
            if (!sum.equals(name)) {
                STCraft.LOGGER.warn("Skin '{}' from server does not match its hash", name);
                return;
            }
            Files.createDirectories(CACHE);
            Files.write(CACHE.resolve(name), data);
            TRIED.add(name);
            load(CACHE.resolve(name), CACHE, name);
        } catch (Exception e) {
            STCraft.LOGGER.warn("Skin '{}' from server failed: {}", name, e.toString());
        }
    }

    /** При выходе из мира: на другом сервере запросы нужно слать заново. */
    public static void reset() {
        TRIED.clear();
        REQUESTED.clear();
    }

    public static List<String> list() {
        List<String> names = new ArrayList<>();
        try {
            Files.createDirectories(DIR);
            try (Stream<Path> s = Files.list(DIR)) {
                s.map(p -> p.getFileName().toString())
                        .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".png"))
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .forEach(names::add);
            }
        } catch (Exception e) {
            STCraft.LOGGER.warn("Cannot list skins: {}", e.toString());
        }
        return names;
    }

    private static boolean load(Path file, Path root, String name) {
        try {
            Path p = file.normalize();
            if (!p.startsWith(root)) throw new IllegalArgumentException("вне папки скинов");
            if (!Files.isRegularFile(p)) return false;
            NativeImage img;
            try (InputStream in = Files.newInputStream(p)) {
                img = NativeImage.read(in);
            }
            if (img.getWidth() != 64 || img.getHeight() != 64) {
                String size = img.getWidth() + "x" + img.getHeight();
                img.close();
                throw new IllegalStateException("нужен скин 64x64, получен " + size);
            }
            ResourceLocation id = STCraft.id("skin/" + Integer.toHexString(name.hashCode()));
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(img));
            READY.put(name, id);
            return true;
        } catch (Exception e) {
            STCraft.LOGGER.warn("Skin '{}' failed: {}", name, e.toString());
            return false;
        }
    }
}