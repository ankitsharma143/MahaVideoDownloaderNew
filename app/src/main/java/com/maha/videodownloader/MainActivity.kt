package com.maha.videodownloader

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.maha.videodownloader.databinding.ActivityMainBinding
import com.maha.videodownloader.ui.browser.BrowserFragment
import com.maha.videodownloader.ui.downloads.DownloadsFragment
import com.maha.videodownloader.ui.home.HomeFragment
import com.maha.videodownloader.util.PermissionHelper

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val homeFragment = HomeFragment()
    private val browserFragment = BrowserFragment()
    private val downloadsFragment = DownloadsFragment()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val missing = PermissionHelper.missingPermissions(this)
        if (missing.isNotEmpty()) permissionLauncher.launch(missing)

        if (savedInstanceState == null) switchFragment(homeFragment)

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> switchFragment(homeFragment)
                R.id.nav_browser -> switchFragment(browserFragment)
                R.id.nav_downloads -> switchFragment(downloadsFragment)
                else -> false
            }
        }

        handleSharedIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedIntent(intent)
    }

    private fun handleSharedIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val url = Regex("""https?://\S+""").find(sharedText)?.value ?: sharedText
            if (url.isNotBlank()) {
                binding.bottomNav.selectedItemId = R.id.nav_home
                binding.root.post { homeFragment.prefillAndAnalyze(url) }
            }
        }
    }

    fun openBrowserTab() {
        binding.bottomNav.selectedItemId = R.id.nav_browser
    }

    private fun switchFragment(fragment: Fragment): Boolean {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
        return true
    }
}
