package com.smarttijara.product;

import java.util.ArrayList;
import java.util.List;

/** Sequential text, then images, then video. A failed asset does not undo earlier sends. */
public final class ProductChannelMediaFanout {
    private ProductChannelMediaFanout() {}

    public interface Transport {
        boolean sendText();

        boolean sendAsset(OutboundProductMedia asset);
    }

    public record AssetResult(OutboundProductMedia asset, boolean sent) {}

    public record Result(boolean textSent, List<AssetResult> assets) {}

    public static Result send(List<OutboundProductMedia> assets, Transport transport) {
        if (!transport.sendText()) {
            return new Result(false, List.of());
        }
        List<AssetResult> results = new ArrayList<>();
        for (OutboundProductMedia asset : assets) {
            boolean sent;
            try {
                sent = transport.sendAsset(asset);
            } catch (RuntimeException failure) {
                sent = false;
            }
            results.add(new AssetResult(asset, sent));
        }
        return new Result(true, List.copyOf(results));
    }
}
