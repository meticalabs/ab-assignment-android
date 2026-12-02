package com.metica.abassignment.sample

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.metica.abassignment.ABAssignment

/** Two buttons: start ads (decides the group) and show an interstitial with a tagged placement. */
class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(padding, padding, padding, padding)

        status = TextView(this)
        // Safe at any time: does not decide the group.
        status.text = getString(R.string.user_id, ABAssignment.userId)

        val startAds = Button(this)
        startAds.setText(R.string.start_ads)
        startAds.setOnClickListener {
            AdsStarter.initializeAds { message -> append(message) }
        }

        val showInterstitial = Button(this)
        showInterstitial.setText(R.string.show_interstitial)
        showInterstitial.setOnClickListener {
            if (AdsStarter.adsInitialized) {
                append("placement " + AdsStarter.showInterstitial("LevelComplete"))
            }
        }

        root.addView(startAds)
        root.addView(showInterstitial)
        root.addView(status)
        setContentView(root)
    }

    private fun append(line: String) {
        status.append("\n" + line)
    }
}
