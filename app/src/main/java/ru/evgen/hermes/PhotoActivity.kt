package ru.evgen.hermes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2

/**
 * Full-screen photo viewer — one photo, or every photo of the message it came
 * from, swiped horizontally.
 *
 * The transcript thumbnail is small and cropped; a picture that is worth sending
 * is worth being able to see whole. Telegram's viewer is the model: black
 * canvas, tap or swipe-down to close, a counter when there is more than one.
 *
 * The bytes are already on disk by the time a thumbnail was drawn, so opening
 * the viewer is usually instant; a cold open (tapped before the thumbnail
 * finished) shows a spinner and fetches through the same cache.
 */
class PhotoActivity : FragmentActivity() {

    private lateinit var pager: ViewPager2
    private lateinit var counter: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        Diag.init(this)
        // The viewer is a black canvas by design — no palette. Applying the app
        // theme would put a light background behind the photo on Latte and a
        // rounded card behind it under «Omarchy», both of which defeat the point.
        setContentView(R.layout.activity_photo)

        pager = findViewById(R.id.photoPager)
        counter = findViewById(R.id.photoCounter)

        val paths = intent.getStringArrayListExtra(EXTRA_PATHS).orEmpty()
        val start = intent.getIntExtra(EXTRA_INDEX, 0)
        if (paths.isEmpty()) {
            finish()
            return
        }

        pager.adapter = PhotoPages(paths)
        pager.setCurrentItem(start.coerceIn(0, paths.lastIndex), false)
        renderCounter(start, paths.size)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = renderCounter(position, paths.size)
        })

        findViewById<View>(R.id.photoClose).setOnClickListener { finish() }
    }

    private fun renderCounter(index: Int, total: Int) {
        if (total <= 1) {
            counter.visibility = View.GONE
            return
        }
        counter.visibility = View.VISIBLE
        counter.text = "${index + 1} / $total"
    }

    private inner class PhotoPages(private val paths: List<String>) : FragmentStateAdapter(this) {
        override fun getItemCount() = paths.size
        override fun createFragment(position: Int) = PhotoFragment.newInstance(paths[position])
    }

    companion object {
        private const val EXTRA_PATHS = "paths"
        private const val EXTRA_INDEX = "index"

        /** Opens [path], with [siblings] for the horizontal swipe. */
        fun open(context: Context, path: String, siblings: List<String>) {
            val list = (if (siblings.contains(path)) siblings else listOf(path)).toMutableList()
            // A List<String> survives the bundle; the index is resolved after the
            // list is final, so a dedupe above cannot point at the wrong photo.
            val index = list.indexOf(path).coerceAtLeast(0)
            val intent = Intent(context, PhotoActivity::class.java).apply {
                putStringArrayListExtra(EXTRA_PATHS, ArrayList(list))
                putExtra(EXTRA_INDEX, index)
            }
            context.startActivity(intent)
        }
    }
}

/** One page of the viewer: a photo, a spinner until it decodes, an error line. */
class PhotoFragment : Fragment(R.layout.item_photo) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val path = arguments?.getString(ARG_PATH) ?: return
        val image = view.findViewById<ImageView>(R.id.photo)
        val progress = view.findViewById<ProgressBar>(R.id.photoProgress)
        val fail = view.findViewById<TextView>(R.id.photoFail)
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels

        val api = ApiClient.get(requireContext())
        ImageCache.load(requireContext(), path, screenW, screenH, { api.readDataUrl(it) }) { bitmap ->
            activity?.runOnUiThread {
                progress.visibility = View.GONE
                when {
                    bitmap == null -> fail.visibility = View.VISIBLE
                    else -> {
                        image.setImageBitmap(bitmap)
                        image.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    companion object {
        private const val ARG_PATH = "path"
        fun newInstance(path: String) = PhotoFragment().apply {
            arguments = Bundle().apply { putString(ARG_PATH, path) }
        }
    }
}
