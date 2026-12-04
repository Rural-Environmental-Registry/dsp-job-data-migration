package br.car.dsp_batch.batch.reader;

/**
 * Optional semi-open partition bounds ({@code pk >= min}, {@code pk < max}).
 */
public record SemiOpenPkRange(Long minId, Long maxId, String minIdText, String maxIdText) {

    public static SemiOpenPkRange forIntegerLike(Long minId, Long maxId) {
        return new SemiOpenPkRange(minId, maxId, null, null);
    }

    public static SemiOpenPkRange forText(String minId, String maxId) {
        return new SemiOpenPkRange(null, null, minId, maxId);
    }

    public boolean hasMin() {
        if (minId != null) {
            return true;
        }
        return minIdText != null && !minIdText.isBlank();
    }

    public boolean hasMax() {
        if (maxId != null) {
            return true;
        }
        return maxIdText != null && !maxIdText.isBlank();
    }
}