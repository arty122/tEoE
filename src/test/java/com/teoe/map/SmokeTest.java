package com.teoe.map;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Verifica che i test vedano le classi del source set client. */
class SmokeTest {
	@Test
	void clientClassesAreVisible() {
		assertEquals("teoe_map", TeoeMapClient.MOD_ID);
	}
}
