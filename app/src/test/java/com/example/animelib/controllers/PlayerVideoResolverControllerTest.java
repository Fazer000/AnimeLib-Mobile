package com.example.animelib.controllers;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlayerVideoResolverControllerTest {

    @Test
    @SuppressWarnings("ConstantConditions")
    public void isHttpNotFoundError_detects404And410Only() {
        HttpDataSource.InvalidResponseCodeException http404 = new HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertTrue(PlayerVideoResolverController.isHttpNotFoundError(new IOException("wrapped", http404)));

        HttpDataSource.InvalidResponseCodeException http410 = new HttpDataSource.InvalidResponseCodeException(
                410,
                "Gone",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertTrue(PlayerVideoResolverController.isHttpNotFoundError(http410));

        HttpDataSource.InvalidResponseCodeException http503 = new HttpDataSource.InvalidResponseCodeException(
                503,
                "Service Unavailable",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError(http503));
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError(new IOException("timeout")));
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError((Throwable) null));
        assertFalse(PlayerVideoResolverController.isHttpNotFoundError((PlaybackException) null));
    }

    @Test
    @SuppressWarnings("ConstantConditions")
    public void isHttpForbiddenError_detects403Only() {
        HttpDataSource.InvalidResponseCodeException http403 = new HttpDataSource.InvalidResponseCodeException(
                403,
                "Forbidden",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertTrue(PlayerVideoResolverController.isHttpForbiddenError(new IOException("wrapped", http403)));

        HttpDataSource.InvalidResponseCodeException http404 = new HttpDataSource.InvalidResponseCodeException(
                404,
                "Not Found",
                null,
                Collections.emptyMap(),
                null,
                new byte[0]
        );
        assertFalse(PlayerVideoResolverController.isHttpForbiddenError(http404));
        assertFalse(PlayerVideoResolverController.isHttpForbiddenError((Throwable) null));
        assertFalse(PlayerVideoResolverController.isHttpForbiddenError((PlaybackException) null));
    }
}
