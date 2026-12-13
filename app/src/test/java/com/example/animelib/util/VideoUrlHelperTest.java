package com.example.animelib.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class VideoUrlHelperTest {

    @Test
    public void toAbsoluteVideoUrl_resolvesRelativeProtocolRelativeAndCdnDomains() {
        assertNull(VideoUrlHelper.toAbsoluteVideoUrl(null, VideoUrlHelper.DOMAIN_MAIN));
        assertNull(VideoUrlHelper.toAbsoluteVideoUrl("   ", VideoUrlHelper.DOMAIN_MAIN));

        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("https://video2.cdnlibs.org/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("https://video1.cdnlibs.org/.%D0%B0s/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video2.cdnlibs.org/uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_SECONDARY_1)
        );
        assertEquals(
                "https://video1.imglib.info/uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("//video2.cdnlibs.org/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_SECONDARY_2)
        );
        assertEquals(
                "https://external.cdn.example/video.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("//external.cdn.example/video.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video2.cdnlibs.org/uploads/v/720.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("https://video1.cdnlibs.org/.%D0%B0s//uploads/v/720.mp4", VideoUrlHelper.DOMAIN_SECONDARY_1)
        );
    }
}
