package xyz.dawei666.album

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.media3.ui.PlayerView

// 视频播放：Media3 ExoPlayer 硬解（平台 MediaCodec，无 native .so，32 位电视可装）。
// 直链播放 B2 CDN（Worker 服务端签名，与 web <video> 直连同口径）。
// PlayerView 自带遥控器友好控制条：确认播放/暂停、左右快进快退。
class VideoActivity : Activity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        immersive()
        setContentView(R.layout.activity_video)

        playerView = findViewById(R.id.player)
        val pos = intent.getIntExtra("pos", 0)
        val video = Repo.displayVideos.getOrNull(pos)
        if (video == null) {
            finish()
            return
        }
        findViewById<TextView>(R.id.video_title).text = video.title.ifEmpty { "视频" }

        player = ExoPlayer.Builder(this).build().also { p ->
            playerView.player = p
            p.setMediaItem(MediaItem.fromUri(Config.videoUrl(video.videoKey)))
            p.prepare()
            p.playWhenReady = true
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}