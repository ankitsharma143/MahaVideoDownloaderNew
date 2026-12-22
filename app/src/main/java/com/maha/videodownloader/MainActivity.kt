package com.maha.videodownloader

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import androidx.activity.OnBackPressedCallback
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
    private var currentFragment: Fragment = homeFragment

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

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

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    exitFullscreen()
                    return
                }
                if (currentFragment === browserFragment && browserFragment.handleBackPress()) {
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        handleSharedIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedIntent(intent)
    }

    private fun handleSharedIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val url = Regex("https?://\\S+").find(sharedText)?.value ?: sharedText
            if (url.isNotBlank()) {
                binding.bottomNav.selectedItemId = R.id.nav_home
                binding.root.post { homeFragment.prefillAndAnalyze(url) }
            }
        }
    }

    fun openBrowserTab(privateMode: Boolean = false) {
        binding.bottomNav.selectedItemId = R.id.nav_browser
        binding.root.post { browserFragment.setPrivateMode(privateMode) }
    }

    fun enterFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        if (view == null) return
        customView = view
        customViewCallback = callback
        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.addView(view)
        binding.fullscreenContainer.visibility = View.VISIBLE
    }

    fun exitFullscreen() {
        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.visibility = View.GONE
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
    }

    private fun switchFragment(fragment: Fragment): Boolean {
        currentFragment = fragment
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
        return true
    }
}
