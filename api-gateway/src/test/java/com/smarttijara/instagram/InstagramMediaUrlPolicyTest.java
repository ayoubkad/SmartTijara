package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import javax.imageio.ImageIO;
import org.apache.http.HttpVersion;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.conn.DnsResolver;
import org.apache.http.entity.BasicHttpEntity;
import org.apache.http.message.BasicStatusLine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class InstagramMediaUrlPolicyTest {
    private final InstagramProperties properties = new InstagramProperties();
    private final DnsResolver resolver = mock(DnsResolver.class);
    private final InstagramMediaUrlPolicy.Transport transport = mock(InstagramMediaUrlPolicy.Transport.class);
    private InstagramMediaUrlPolicy policy;

    @BeforeEach void setup() throws Exception {
        policy = new InstagramMediaUrlPolicy(properties, resolver, transport);
        when(resolver.resolve(anyString())).thenReturn(new InetAddress[]{InetAddress.getByName("8.8.8.8")});
        when(transport.fetch(any(), any(), anyInt(), anyInt()))
                .thenReturn(new InstagramMediaUrlPolicy.Downloaded(image("png"), "image/png"));
    }

    @AfterEach void cleanup() { policy.close(); }

    @ParameterizedTest @CsvSource({"png,image/png,png", "jpg,image/jpeg,jpg"})
    void downloadsValidatedImageWithoutChangingItsBytes(String format, String mime, String extension) throws Exception {
        byte[] bytes = image(format);
        when(transport.fetch(any(), any(), anyInt(), anyInt())).thenReturn(new InstagramMediaUrlPolicy.Downloaded(bytes, mime + "; charset=binary"));
        var media = policy.download("https://lookaside.fbsbx.com/ig_messaging_cdn/?asset_id=synthetic", true);
        assertThat(media.bytes()).isEqualTo(bytes);
        assertThat(media.mimeType()).isEqualTo(mime);
        assertThat(media.extension()).isEqualTo(extension);
        verify(transport).fetch(any(), aryEq(new InetAddress[]{InetAddress.getByName("8.8.8.8")}), eq(8_000_000), eq(15_000));
    }

    @ParameterizedTest @ValueSource(strings={"http://lookaside.fbsbx.com/a", "https://lookaside.fbsbx.com:8443/a",
            "https://user:password@lookaside.fbsbx.com/a", "https://lookaside.fbsbx.com.evil.test/a",
            "https://evilfbcdn.net/a", "https://localhost/a", "https://127.0.0.1/a", "https://[::1]/a",
            "https://res.cloudinary.com/demo/a", "https://lookaside.fbsbx.com./a", "https://lookaside.fbsbx.com/a#secret"})
    void rejectsUntrustedUrlsBeforeResolvingDns(String url) {
        assertFailure(() -> policy.download(url, true), "MEDIA_URL_REJECTED", false);
        verifyNoInteractions(resolver);
        verifyNoInteractions(transport);
    }

    @Test void productDownloadsUseOnlyTheExactCloudinaryHost() {
        assertThat(policy.download("https://res.cloudinary.com/demo/image/upload/a.png", false).mimeType()).isEqualTo("image/png");
        assertFailure(() -> policy.download("https://res.cloudinary.com.evil.test/a", false), "MEDIA_URL_REJECTED", false);
    }

    @ParameterizedTest @ValueSource(strings={"0.0.0.0", "10.0.0.1", "127.0.0.1", "169.254.169.254", "172.16.1.1",
            "192.168.1.1", "100.64.0.1", "192.0.0.8", "192.0.2.1", "198.18.0.1", "198.51.100.1", "203.0.113.1",
            "224.0.0.1", "240.0.0.1", "::", "::1", "fe80::1", "fc00::1", "ff02::1", "2001:db8::1", "2002:0808:0808::1"})
    void rejectsEveryNonPublicAddressEvenWhenDnsAlsoReturnsAPublicAddress(String unsafe) throws Exception {
        when(resolver.resolve(anyString())).thenReturn(new InetAddress[]{InetAddress.getByName("8.8.8.8"), InetAddress.getByName(unsafe)});
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_ADDRESS_REJECTED", false);
        verifyNoInteractions(transport);
    }

    @Test void pinsTheValidatedDnsAnswersWithoutResolvingTheHostnameAgain() throws Exception {
        InetAddress original = InetAddress.getByName("2606:4700:4700::1111");
        InetAddress[] addresses = {original};
        DnsResolver pinned = InstagramMediaUrlPolicy.pinnedResolver("lookaside.fbsbx.com", addresses);
        addresses[0] = InetAddress.getByName("127.0.0.1");
        assertThat(pinned.resolve("lookaside.fbsbx.com")).containsExactly(original);
        assertThatThrownBy(() -> pinned.resolve("other.fbcdn.net")).isInstanceOf(UnknownHostException.class);
    }

    @Test void rejectsMimeMismatchAndMalformedImages() throws Exception {
        when(transport.fetch(any(), any(), anyInt(), anyInt())).thenReturn(new InstagramMediaUrlPolicy.Downloaded(image("png"), "image/jpeg"));
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_MIME_REJECTED", false);
        when(transport.fetch(any(), any(), anyInt(), anyInt())).thenReturn(new InstagramMediaUrlPolicy.Downloaded(new byte[]{(byte)255,(byte)216,(byte)255}, "image/jpeg"));
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_INVALID_IMAGE", false);
    }

    @Test void enforcesBytesAndDecodedDimensions() {
        properties.setMediaMaxBytes(4);
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_TOO_LARGE", false);
        properties.setMediaMaxBytes(8_000_000);
        properties.setMediaMaxPixels(1);
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_DIMENSIONS_REJECTED", false);
    }

    @Test void rejectsPngHeadersWithoutImageData() throws Exception {
        byte[] header = java.util.Arrays.copyOf(image("png"), 33);
        when(transport.fetch(any(), any(), anyInt(), anyInt()))
                .thenReturn(new InstagramMediaUrlPolicy.Downloaded(header, "image/png"));
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_INVALID_IMAGE", false);
    }

    @Test void rejectsTruncatedJpegEvenWhenItsDimensionsCanBeRead() throws Exception {
        byte[] bytes = image("jpg");
        byte[] truncated = java.util.Arrays.copyOf(bytes, bytes.length - 2);
        when(transport.fetch(any(), any(), anyInt(), anyInt()))
                .thenReturn(new InstagramMediaUrlPolicy.Downloaded(truncated, "image/jpeg"));
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_INVALID_IMAGE", false);
    }

    @ParameterizedTest @CsvSource({"301,MEDIA_REDIRECT_REJECTED,false", "307,MEDIA_REDIRECT_REJECTED,false",
            "403,MEDIA_EXPIRED,false", "410,MEDIA_EXPIRED,false", "429,MEDIA_HTTP_REJECTED,true", "503,MEDIA_HTTP_REJECTED,true"})
    void refusesRedirectsAndClassifiesProviderErrors(int status, String reason, boolean retryable) throws Exception {
        var response = response(status, new byte[0]);
        assertFailure(() -> InstagramMediaUrlPolicy.readResponse(response, 8_000_000), reason, retryable);
    }

    @Test void limitsChunkedBodiesWithoutTrustingContentLength() throws Exception {
        var response = response(200, new byte[33]);
        assertFailure(() -> InstagramMediaUrlPolicy.readResponse(response, 32), "MEDIA_TOO_LARGE", false);
    }

    @Test void enforcesATotalDownloadDeadlineAndAbortsTheRequest() throws Exception {
        properties.setMediaTimeoutSeconds(1);
        var observed = new java.util.concurrent.atomic.AtomicReference<HttpGet>();
        when(transport.fetch(any(), any(), anyInt(), anyInt())).thenAnswer(invocation -> {
            observed.set(invocation.getArgument(0));
            Thread.sleep(5000);
            return new InstagramMediaUrlPolicy.Downloaded(image("png"), "image/png");
        });
        assertFailure(() -> policy.download("https://scontent.cdninstagram.com/a", true), "MEDIA_TIMEOUT", true);
        assertThat(observed.get().isAborted()).isTrue();
    }

    @Test void doesNotExposeProviderUrlsOrExceptionMessages() throws Exception {
        when(transport.fetch(any(), any(), anyInt(), anyInt())).thenThrow(new IOException("https://provider.test/?access_token=secret"));
        assertThatThrownBy(() -> policy.download("https://scontent.cdninstagram.com/a", true))
                .isInstanceOf(InstagramMediaUrlPolicy.MediaFailure.class).hasMessage("MEDIA_DOWNLOAD_FAILED").hasNoCause();
    }

    private static byte[] image(String format) throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), format, output);
        return output.toByteArray();
    }

    private static CloseableHttpResponse response(int status, byte[] bytes) {
        var response = mock(CloseableHttpResponse.class);
        when(response.getStatusLine()).thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, status, "synthetic"));
        var entity = new BasicHttpEntity();
        entity.setContent(new ByteArrayInputStream(bytes));
        entity.setContentType("image/png");
        when(response.getEntity()).thenReturn(entity);
        return response;
    }

    private static void assertFailure(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String reason, boolean retryable) {
        assertThatThrownBy(action).isInstanceOfSatisfying(InstagramMediaUrlPolicy.MediaFailure.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.retryable()).isEqualTo(retryable);
        });
    }
}
