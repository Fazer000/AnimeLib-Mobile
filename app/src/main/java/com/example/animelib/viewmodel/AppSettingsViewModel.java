package com.example.animelib.viewmodel;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.example.animelib.data.AppDatabase;
import com.example.animelib.data.AppSettings;
import com.example.animelib.data.AppSettingsDao;

public class AppSettingsViewModel extends AndroidViewModel {
    private AppSettingsDao appSettingsDao;
    private LiveData<AppSettings> settings;
    private MutableLiveData<Boolean> isLoading = new MutableLiveData<>(false);

    public AppSettingsViewModel(@NonNull Application application) {
        super(application);
        AppDatabase db = AppDatabase.getDatabase(application);
        appSettingsDao = db.appSettingsDao();
        settings = appSettingsDao.getSettings();
    }

    public LiveData<AppSettings> getSettings() {
        return settings;
    }

    public LiveData<Boolean> getIsLoading() {
        return isLoading;
    }

    public void saveSettings(String siteUrl) {
        isLoading.postValue(true);
        try {
            com.example.animelib.data.DatabaseManager.getInstance(getApplication()).saveSiteUrl(siteUrl);
        } finally {
            isLoading.postValue(false);
        }
    }

    public void updateSettings(String siteUrl) {
        saveSettings(siteUrl);
    }

    public int getSettingsCount() {
        return appSettingsDao.getSettingsCount();
    }
}
