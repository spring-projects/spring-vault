/*
 * Copyright 2026-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springframework.vault.core;

import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.vault.client.RestTemplateBuilder;
import org.springframework.vault.client.VaultClient;
import org.springframework.vault.client.VaultEndpoint;
import org.springframework.vault.core.VaultKeyValueOperationsSupport.KeyValueBackend;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/**
 * Tests for typed KV v2 reads with client-specific message converters.
 *
 * @author Max B
 */
class VaultKeyValueMapperUnitTests {

	private static final String RESPONSE = """
			{"data":{"data":{"value":"stored"},"metadata":{"version":2}}}
			""";

	@Test // GH-1130
	void shouldUseEachClientsDeserializer() {

		RestClient.Builder http = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();
		server.expect(ExpectedCount.times(3), requestTo("secret/data/item"))
				.andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));

		VaultClient.Builder builder = VaultClient.builder(http.build());
		VaultClient first = withPrefix(builder, "first-");
		VaultClient second = withPrefix(builder, "second-");

		assertThat(read(first).value()).isEqualTo("first-stored");
		assertThat(read(second).value()).isEqualTo("second-stored");
		assertThat(read(first).value()).isEqualTo("first-stored");
		server.verify();
	}

	@Test // GH-1130
	void shouldUseRestTemplateDeserializer() {

		RestTemplateBuilder builder = RestTemplateBuilder.builder().endpoint(VaultEndpoint.create("localhost", 8200))
				.customizers(template -> {
					template.getMessageConverters().add(0, converter("legacy-"));
					MockRestServiceServer.bindTo(template).build().expect(anything())
							.andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));
				});

		var operations = new VaultTemplate(builder).opsForKeyValue("secret", KeyValueBackend.KV_2);
		assertThat(operations.get("item", Secret.class).getRequiredData().value()).isEqualTo("legacy-stored");
	}

	@Test // GH-1130
	void shouldReadWithDefaultConvertersAndPropagateInvalidData() {

		RestClient.Builder http = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();
		server.expect(requestTo("secret/data/item")).andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));
		server.expect(requestTo("secret/data/item"))
				.andRespond(withSuccess(RESPONSE.replace("\"stored\"", "[]"), MediaType.APPLICATION_JSON));

		VaultClient client = VaultClient.builder(http.build()).build();

		assertThat(read(client).value()).isEqualTo("stored");
		assertThatExceptionOfType(MismatchedInputException.class).isThrownBy(() -> read(client));
		server.verify();
	}

	private static Secret read(VaultClient client) {
		return new VaultTemplate(client).opsForKeyValue("secret", KeyValueBackend.KV_2)
				.get("item", Secret.class).getRequiredData();
	}

	private static VaultClient withPrefix(VaultClient.Builder builder, String prefix) {
		return builder.configureRestClient(http -> http.configureMessageConverters(converters -> converters
				.configureMessageConvertersList(list -> list.add(0, converter(prefix))))).build();
	}

	private static JacksonJsonHttpMessageConverter converter(String prefix) {

		SimpleModule module = new SimpleModule();
		module.addDeserializer(Secret.class, new ValueDeserializer<>() {

			@Override
			public Secret deserialize(JsonParser parser, DeserializationContext context) {
				return new Secret(prefix + context.readTree(parser).get("value").asString());
			}

		});
		return new JacksonJsonHttpMessageConverter(JsonMapper.builder().addModule(module).build());
	}

	record Secret(String value) {
	}

}
