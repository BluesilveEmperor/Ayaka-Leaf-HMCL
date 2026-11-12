// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of [FeatureEnvironment]: the registration-policy and Pro
/// feature gating rules, the advanced environment parsing and the stable
/// fingerprint that drives the ContainerProfile drift detection.
@NotNullByDefault
public final class FeatureEnvironmentTest {

    /// Returns the value of the first variable with the given key.
    private static @Nullable String valueOf(List<FeatureEnvironment.EnvVar> vars, String key) {
        for (FeatureEnvironment.EnvVar var : vars) {
            if (var.key().equals(key)) {
                return var.value();
            }
        }
        return null;
    }

    @Test
    public void testFingerprintIsOrderInsensitive() {
        List<FeatureEnvironment.EnvVar> first = List.of(
                new FeatureEnvironment.EnvVar("A", "1"),
                new FeatureEnvironment.EnvVar("B", "2"));
        List<FeatureEnvironment.EnvVar> second = List.of(
                new FeatureEnvironment.EnvVar("B", "2"),
                new FeatureEnvironment.EnvVar("A", "1"));
        assertEquals(FeatureEnvironment.computeFingerprint(first),
                FeatureEnvironment.computeFingerprint(second));
    }

    @Test
    public void testFingerprintDetectsValueChange() {
        List<FeatureEnvironment.EnvVar> first = List.of(
                new FeatureEnvironment.EnvVar("A", "1"));
        List<FeatureEnvironment.EnvVar> second = List.of(
                new FeatureEnvironment.EnvVar("A", "2"));
        assertNotEquals(FeatureEnvironment.computeFingerprint(first),
                FeatureEnvironment.computeFingerprint(second));
    }

    @Test
    public void testFingerprintFormatIsSixteenHexCharacters() {
        String fingerprint = FeatureEnvironment.computeFingerprint(List.of(
                new FeatureEnvironment.EnvVar("A", "1")));
        assertTrue(fingerprint.matches("[0-9a-f]{16}"), "fingerprint was " + fingerprint);
    }

    @Test
    public void testRegistrationOpenInjectsAllowFlag() {
        TestConfig config = new TestConfig();
        config.registrationMode = AyakaleafConfig.REGISTRATION_OPEN;
        List<FeatureEnvironment.EnvVar> vars = FeatureEnvironment.build(config).vars();
        assertEquals("true", valueOf(vars, "OVERLEAF_ALLOW_PUBLIC_REGISTRATION"));
    }

    @Test
    public void testRegistrationClosedInjectsNothing() {
        TestConfig config = new TestConfig();
        config.registrationMode = AyakaleafConfig.REGISTRATION_CLOSED;
        List<FeatureEnvironment.EnvVar> vars = FeatureEnvironment.build(config).vars();
        assertNull(valueOf(vars, "OVERLEAF_ALLOW_PUBLIC_REGISTRATION"));
    }

    @Test
    public void testRegistrationDomainListStripsSeparators() {
        TestConfig config = new TestConfig();
        config.registrationMode = AyakaleafConfig.REGISTRATION_DOMAIN_LIST;
        config.registrationDomains = "a.edu\nb.edu c.edu";
        List<FeatureEnvironment.EnvVar> vars = FeatureEnvironment.build(config).vars();
        assertEquals("a.edub.educ.edu", valueOf(vars, "OVERLEAF_ALLOW_PUBLIC_REGISTRATION"));
    }

    @Test
    public void testAiFeatureRequiresCompleteCredentials() {
        TestConfig config = new TestConfig();
        config.aiEnabled = true;
        config.aiBaseUrl = "https://api.example.com";
        config.aiModel = "gpt-test";
        // The API key is blank: the whole AI block must stay out.
        List<FeatureEnvironment.EnvVar> vars = FeatureEnvironment.build(config).vars();
        assertNull(valueOf(vars, "AI_ENABLED"));

        config.aiApiKey = "key";
        vars = FeatureEnvironment.build(config).vars();
        assertEquals("true", valueOf(vars, "AI_ENABLED"));
        assertEquals("https://api.example.com", valueOf(vars, "AI_BASE_URL"));
        assertEquals("key", valueOf(vars, "AI_API_KEY"));
        assertEquals("gpt-test", valueOf(vars, "AI_MODEL"));
    }

    @Test
    public void testAdvancedEnvParsesVerbatimLines() {
        TestConfig config = new TestConfig();
        config.advancedEnv = "# comment\nCUSTOM_A=1\n\nBROKEN LINE\n  CUSTOM_B = spaced  \n";
        List<FeatureEnvironment.EnvVar> vars = FeatureEnvironment.build(config).vars();
        assertEquals("1", valueOf(vars, "CUSTOM_A"));
        assertEquals("spaced", valueOf(vars, "CUSTOM_B"));
        assertNull(valueOf(vars, "BROKEN"));
    }

    @Test
    public void testFingerprintChangesWhenAFeatureToggles() {
        TestConfig config = new TestConfig();
        config.hibpEnabled = false;
        String before = FeatureEnvironment.build(config).fingerprint();

        config.hibpEnabled = true;
        String after = FeatureEnvironment.build(config).fingerprint();
        assertNotEquals(before, after);
    }

    @Test
    public void testFingerprintStableForEqualConfigurations() {
        TestConfig first = new TestConfig();
        TestConfig second = new TestConfig();
        first.gitBridgeEnabled = true;
        second.gitBridgeEnabled = true;
        assertEquals(FeatureEnvironment.build(first).fingerprint(),
                FeatureEnvironment.build(second).fingerprint());
    }
}
