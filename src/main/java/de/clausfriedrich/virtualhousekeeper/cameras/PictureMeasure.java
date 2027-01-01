package de.clausfriedrich.virtualhousekeeper.cameras;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Iterator;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * How much there is to see in a picture. It is shrunk to shades of grey, which also removes most of the
 * noise, and divided into {@value #COLUMNS} x {@value #ROWS} fields. A field whose shades hardly differ is
 * empty. A covered lens leaves almost all fields empty; the time and the logo the camera writes into the
 * picture fill only a few.
 *
 * @param empty      share of empty fields in percent
 * @param brightness mean brightness, 0 (black) to 255 (white)
 * @param contrast   standard deviation within the median field; shows how far a picture is from the limit
 */
record PictureMeasure(int empty, int brightness, double contrast) {

	static final int COLUMNS = 16;

	static final int ROWS = 9;

	/** Small points per field and direction. */
	private static final int POINTS = 10;

	/** A field whose shades deviate less than this is empty. */
	static final double EMPTY_BELOW = 4;

	private static final long MAX_PIXELS = 64_000_000;

	/** @throws PictureSource.PictureException if the bytes are no readable picture */
	static PictureMeasure of(byte[] jpeg) {
		BufferedImage image = read(jpeg);
		int width = COLUMNS * POINTS;
		int height = ROWS * POINTS;
		double[] sum = new double[width * height];
		int[] count = new int[width * height];
		for (int y = 0; y < image.getHeight(); y++) {
			for (int x = 0; x < image.getWidth(); x++) {
				int rgb = image.getRGB(x, y);
				int i = y * height / image.getHeight() * width + x * width / image.getWidth();
				sum[i] += 0.299 * (rgb >> 16 & 0xff) + 0.587 * (rgb >> 8 & 0xff) + 0.114 * (rgb & 0xff);
				count[i]++;
			}
		}
		double total = 0;
		double[] deviations = new double[COLUMNS * ROWS];
		for (int field = 0; field < deviations.length; field++) {
			double s = 0;
			double squares = 0;
			for (int p = 0; p < POINTS * POINTS; p++) {
				int i = (field / COLUMNS * POINTS + p / POINTS) * width + field % COLUMNS * POINTS + p % POINTS;
				double grey = sum[i] / count[i];
				s += grey;
				squares += grey * grey;
			}
			int n = POINTS * POINTS;
			total += s / n;
			deviations[field] = Math.sqrt(Math.max(0, squares / n - s / n * (s / n)));
		}
		Arrays.sort(deviations);
		long empty = Arrays.stream(deviations).filter(d -> d < EMPTY_BELOW).count();
		return new PictureMeasure((int) Math.round(100.0 * empty / deviations.length),
				(int) Math.round(total / deviations.length), deviations[deviations.length / 2]);
	}

	/** Reads only every n-th pixel of a large picture, which saves most of the memory. */
	private static BufferedImage read(byte[] jpeg) {
		try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(jpeg))) {
			Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("jpeg");
			ImageReader reader = readers.next();
			try {
				reader.setInput(in, true, true);
				int width = reader.getWidth(0);
				int height = reader.getHeight(0);
				if (width < COLUMNS * POINTS || height < ROWS * POINTS || (long) width * height > MAX_PIXELS) {
					throw new PictureSource.PictureException("the picture has an unusual size: " + width + " x " + height);
				}
				int step = Math.max(1, Math.min(width / (COLUMNS * POINTS * 3), height / (ROWS * POINTS * 3)));
				ImageReadParam param = reader.getDefaultReadParam();
				param.setSourceSubsampling(step, step, 0, 0);
				return reader.read(0, param);
			}
			finally {
				reader.dispose();
			}
		}
		catch (IOException | IllegalArgumentException e) {
			throw new PictureSource.PictureException("the picture cannot be read");
		}
	}

}
