/*
 * Copyright © 2015 The Gravitee team (http://gravitee.io)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.gravitee.fetcher.bitbucket;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.gravitee.fetcher.api.FetcherException;
import io.vertx.core.Vertx;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.test.util.ReflectionTestUtils;

class BitbucketFetcher_AllowedUrlsTest {

    @RegisterExtension
    static WireMockExtension wiremock = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private static final String NOT_ALLOWED = "not allowed";

    private Vertx vertx;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        wiremock.stubFor(
            get(urlEqualTo("/2.0/repositories/MyUserName/MyRepo/src/MyBranch/path/to/file")).willReturn(
                aResponse().withStatus(200).withBody("ok")
            )
        );
    }

    @AfterEach
    void tearDown() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    void should_only_allow_the_bitbucket_cloud_api_by_default() {
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0");

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class).hasMessageContaining(NOT_ALLOWED);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_fetch_from_a_url_of_the_allowed_list() throws Exception {
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", "https://api.bitbucket.org/2.0, " + wiremock.baseUrl() + "/2.0");

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("ok");
    }

    @Test
    void should_refuse_another_port_of_an_allowed_host() {
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", "http://localhost:1/2.0");

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class).hasMessageContaining(NOT_ALLOWED);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_another_scheme_of_an_allowed_host() {
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", "https://localhost:" + wiremock.getPort() + "/2.0");

        assertThatThrownBy(fetcher::fetch).isInstanceOf(FetcherException.class).hasMessageContaining(NOT_ALLOWED);
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_a_path_outside_the_allowed_one() {
        for (String path : new String[] { "/2.0x", "/other", "/" }) {
            BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + path, wiremock.baseUrl() + "/2.0");

            assertThatThrownBy(fetcher::fetch).as(path).isInstanceOf(FetcherException.class).hasMessageContaining(NOT_ALLOWED);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_refuse_a_url_whose_path_has_dot_segments() {
        for (String path : new String[] {
            "/2.0/../other",
            "/2.0/./other",
            "/2.0/..",
            "/2.0/%2e%2e/other",
            "/2.0/%2E/other",
            "/2.0/..%2Fother",
            "/2.0/x%2F..%2F..%2Fother",
            "/2.0/..%5Cother",
            "/2.0/..;/other",
            "/2.0/..;x/other",
            "/2.0/%2e%2e;/other",
            "/2.0/..%3B/other",
        }) {
            BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + path, wiremock.baseUrl() + "/2.0");

            assertThatThrownBy(fetcher::fetch)
                .as(path)
                .isInstanceOf(FetcherException.class)
                .hasMessageContaining("The Bitbucket URL path must not contain");
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_ignore_an_entry_with_a_query_a_fragment_or_user_info() {
        for (String entry : new String[] {
            wiremock.baseUrl() + "/2.0?x=1",
            wiremock.baseUrl() + "/2.0#x",
            "http://user:secret@localhost:" + wiremock.getPort() + "/2.0",
            wiremock.baseUrl() + "/other/../2.0",
        }) {
            BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", entry);

            assertThatThrownBy(fetcher::fetch).as(entry).isInstanceOf(FetcherException.class).hasMessageContaining(NOT_ALLOWED);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void should_not_log_the_user_info_of_an_ignored_entry() {
        // Entries are parsed once per value of the setting: this one is used by no other test, so its warning is logged here.
        List<String> warnings = warningsWhileFetching(
            1,
            wiremock.baseUrl() + "/2.0",
            "http://user:secret@localhost:" + wiremock.getPort() + "/user-info-in-the-log"
        );

        assertThat(warnings)
            .anySatisfy(message -> assertThat(message).contains("fetchers.bitbucket.allowedUrls"))
            .allSatisfy(message -> assertThat(message).doesNotContain("secret"));
    }

    @Test
    void should_warn_about_an_ignored_entry_only_once() {
        List<String> warnings = warningsWhileFetching(
            3,
            wiremock.baseUrl() + "/2.0",
            "ftp://warned-once.invalid, " + wiremock.baseUrl() + "/2.0"
        );

        assertThat(warnings)
            .filteredOn(message -> message.contains("fetchers.bitbucket.allowedUrls"))
            .hasSize(1);
    }

    @Test
    void should_resolve_the_allowed_urls_setting_with_its_default() throws Exception {
        String expression = BitbucketFetcher.class.getDeclaredField("allowedUrls").getAnnotation(Value.class).value();
        MutablePropertySources sources = new MutablePropertySources();

        assertThat(new PropertySourcesPropertyResolver(sources).resolveRequiredPlaceholders(expression)).isEqualTo(
            "https://api.bitbucket.org/2.0"
        );

        sources.addFirst(
            new MapPropertySource("node", Map.of("fetchers.bitbucket.allowedUrls", "https://a.example/2.0,https://b.example"))
        );
        assertThat(new PropertySourcesPropertyResolver(sources).resolveRequiredPlaceholders(expression)).isEqualTo(
            "https://a.example/2.0,https://b.example"
        );
    }

    @Test
    void should_ignore_a_trailing_slash_on_either_side() throws Exception {
        assertThat(
            new String(fetcher(wiremock.baseUrl() + "/2.0/", wiremock.baseUrl() + "/2.0").fetch().getContent().readAllBytes())
        ).isEqualTo("ok");
        assertThat(
            new String(fetcher(wiremock.baseUrl() + "/2.0", wiremock.baseUrl() + "/2.0/").fetch().getContent().readAllBytes())
        ).isEqualTo("ok");
    }

    @Test
    void should_allow_any_path_when_the_entry_has_none() throws Exception {
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", wiremock.baseUrl());

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("ok");
    }

    @Test
    void should_compare_the_scheme_and_host_ignoring_case() throws Exception {
        BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", "HTTP://LOCALHOST:" + wiremock.getPort() + "/2.0");

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("ok");
    }

    @Test
    void should_treat_an_omitted_port_as_the_default_one() {
        // Nothing answers for .invalid hosts: an allowed URL fails later, when connecting.
        Throwable withPort = catchThrowable(fetcher("https://bitbucket.invalid:443/2.0", "https://bitbucket.invalid/2.0")::fetch);
        Throwable withoutPort = catchThrowable(fetcher("http://bitbucket.invalid/2.0", "http://bitbucket.invalid:80/2.0")::fetch);

        assertThat(withPort).isInstanceOf(FetcherException.class).hasMessageNotContaining(NOT_ALLOWED);
        assertThat(withoutPort).isInstanceOf(FetcherException.class).hasMessageNotContaining(NOT_ALLOWED);
    }

    @Test
    void should_ignore_an_invalid_entry() throws Exception {
        BitbucketFetcher fetcher = fetcher(
            wiremock.baseUrl() + "/2.0",
            "not a url, localhost:" + wiremock.getPort() + ", " + wiremock.baseUrl() + "/2.0"
        );

        assertThat(new String(fetcher.fetch().getContent().readAllBytes())).isEqualTo("ok");
    }

    @Test
    void should_refuse_every_url_when_no_entry_is_valid() {
        for (String allowedUrls : new String[] { "", " , ", "localhost:" + wiremock.getPort(), "ftp://localhost:" + wiremock.getPort() }) {
            BitbucketFetcher fetcher = fetcher(wiremock.baseUrl() + "/2.0", allowedUrls);

            assertThatThrownBy(fetcher::fetch).as(allowedUrls).isInstanceOf(FetcherException.class).hasMessageContaining(NOT_ALLOWED);
        }
        wiremock.verify(0, anyRequestedFor(anyUrl()));
    }

    private List<String> warningsWhileFetching(int fetches, String bitbucketUrl, String allowedUrls) {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger logger = (Logger) LoggerFactory.getLogger(BitbucketFetcher.class);
        logger.addAppender(logs);
        try {
            for (int i = 0; i < fetches; i++) {
                catchThrowable(fetcher(bitbucketUrl, allowedUrls)::fetch);
            }
        } finally {
            logger.detachAppender(logs);
        }
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private BitbucketFetcher fetcher(String bitbucketUrl, String allowedUrls) {
        BitbucketFetcher fetcher = fetcher(bitbucketUrl);
        ReflectionTestUtils.setField(fetcher, "allowedUrls", allowedUrls);
        return fetcher;
    }

    /** Leaves the allowed URLs unset, as when the node configuration does not define them. */
    private BitbucketFetcher fetcher(String bitbucketUrl) {
        BitbucketFetcherConfiguration config = new BitbucketFetcherConfiguration();
        config.setFilepath("path/to/file");
        config.setUsername("MyUserName");
        config.setRepository("MyRepo");
        config.setBranchOrTag("MyBranch");
        config.setBitbucketUrl(bitbucketUrl);
        BitbucketFetcher fetcher = new BitbucketFetcher(config);
        ReflectionTestUtils.setField(fetcher, "httpClientTimeout", 2_000);
        ReflectionTestUtils.setField(fetcher, "vertx", vertx);
        return fetcher;
    }
}
