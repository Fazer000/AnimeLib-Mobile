package com.example.animelib;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.api.FastDns;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.managers.OfflineSyncManager;
import com.example.animelib.util.ImageLoader;

import java.lang.ref.WeakReference;

public class AnimeLibApplication extends Application {
    private static AnimeLibApplication instance;
    private static volatile WeakReference<Activity> currentActivityRef;
    private volatile int lastTransportSignature = -1;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        FastDns.INSTANCE.attachContext(this);
        registerNetworkDnsInvalidation();
        ImageLoader.init(this);
        DatabaseManager.getInstance(this).preloadCachesAsync();
        OfflineSyncManager.getInstance(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(@NonNull Activity activity) {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    currentActivityRef = new WeakReference<>(activity);
                }
            }

            @Override
            public void onActivityResumed(@NonNull Activity activity) {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    currentActivityRef = new WeakReference<>(activity);
                }
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
            }

            @Override
            public void onActivityStopped(@NonNull Activity activity) {
                WeakReference<Activity> ref = currentActivityRef;
                if (ref != null && ref.get() == activity && (activity.isFinishing() || activity.isDestroyed())) {
                    currentActivityRef = null;
                }
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity activity) {
                WeakReference<Activity> ref = currentActivityRef;
                if (ref != null && ref.get() == activity) {
                    currentActivityRef = null;
                }
            }
        });
    }

    public static AnimeLibApplication getInstance() {
        return instance;
    }

    @Nullable
    public static Activity getCurrentActivity() {
        WeakReference<Activity> ref = currentActivityRef;
        if (ref == null) return null;
        Activity activity = ref.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        return activity;
    }

    private void registerNetworkDnsInvalidation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    FastDns.INSTANCE.clearCache();
                }

                @Override
                public void onLost(@NonNull Network network) {
                    FastDns.INSTANCE.clearCache();
                }

                @Override
                public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                    int sig = 0;
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) sig |= 1;
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) sig |= 2;
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) sig |= 4;
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) sig |= 8;
                    int prev = lastTransportSignature;
                    if (prev != -1 && prev != sig) {
                        FastDns.INSTANCE.clearCache();
                    }
                    lastTransportSignature = sig;
                }
            });
        } catch (Throwable ignored) {
        }
    }
}
