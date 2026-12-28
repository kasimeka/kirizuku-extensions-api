package moe.shizuku.manager.ext.store

import android.content.res.AssetManager

/** For a store that brings no extensions. Android has no public constructor for it. */
internal fun noAssets(): AssetManager =
    AssetManager::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
