package dev.tinydiorama;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;

/** What was chosen in the photo mode; kept between sessions. */
final class Settings {
	static final int[] SIZES = {16, 24, 32, 48, 64, 80, 96, 128, 160, 192, 256};

	enum Shape { SQUARE, ROUND, GLOBE }

	enum Light { WORLD, DAY, SUNSET, NIGHT }

	enum Backdrop { STUDIO, DARK, SKY, PEACH }

	static int size = 48;
	static Shape shape = Shape.SQUARE;
	static boolean figures = true;
	static Light light = Light.WORLD;
	static Backdrop backdrop = Backdrop.STUDIO;
	static float blur = 0.5F;
	static float sharpArea = 0.25F;

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("tiny-diorama.properties");
	}

	static void load() {
		if (!Files.exists(file())) {
			return;
		}
		Properties p = new Properties();
		try (Reader reader = Files.newBufferedReader(file())) {
			p.load(reader);
			size = Math.clamp(Integer.parseInt(p.getProperty("size", "48")), SIZES[0], SIZES[SIZES.length - 1]);
			// Version 1.0 only knew "round".
			shape = Shape.valueOf(p.getProperty("shape", Boolean.parseBoolean(p.getProperty("round")) ? "ROUND" : "SQUARE"));
			figures = Boolean.parseBoolean(p.getProperty("figures", "true"));
			light = Light.valueOf(p.getProperty("light", "WORLD"));
			backdrop = Backdrop.valueOf(p.getProperty("backdrop", "STUDIO"));
			blur = Math.clamp(Float.parseFloat(p.getProperty("blur", "0.5")), 0.0F, 1.0F);
			sharpArea = Math.clamp(Float.parseFloat(p.getProperty("sharpArea", "0.25")), 0.0F, 1.0F);
		} catch (IOException | IllegalArgumentException e) {
			TinyDiorama.LOGGER.warn("Could not read {}, using the defaults for the rest", file(), e);
		}
	}

	static void save() {
		Properties p = new Properties();
		p.setProperty("size", Integer.toString(size));
		p.setProperty("shape", shape.name());
		p.setProperty("figures", Boolean.toString(figures));
		p.setProperty("light", light.name());
		p.setProperty("backdrop", backdrop.name());
		p.setProperty("blur", Float.toString(blur));
		p.setProperty("sharpArea", Float.toString(sharpArea));
		try (Writer writer = Files.newBufferedWriter(file())) {
			p.store(writer, "Tiny Diorama");
		} catch (IOException e) {
			TinyDiorama.LOGGER.warn("Could not save {}", file(), e);
		}
	}

	private Settings() {
	}
}
