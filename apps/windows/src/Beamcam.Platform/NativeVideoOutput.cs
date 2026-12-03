namespace Beamcam;

/// <summary>Decodes with Windows' H.264 decoder (Media Foundation) on its own thread and feeds the
/// virtual camera and the preview. Prefers dropping frames over queueing them: when decoding falls
/// behind, everything queued is dropped and decoding restarts at the next keyframe, which the
/// controller asks the phone for once the decoder is free.</summary>
public sealed class NativeVideoOutput(VirtualCamera? camera, Action<string> onError) : IVideoOutput
{
    public const int PreviewWidth = VirtualCamera.Width / 2;
    public const int PreviewHeight = VirtualCamera.Height / 2;
    const int MaxQueued = 8;
    const int MaxErrors = 60;

    readonly Lock _lock = new();
    readonly Queue<VideoFrame> _queue = new();
    readonly AutoResetEvent _wake = new(false);
    Thread? _worker;
    IntPtr _video;
    volatile int _rotation;
    volatile bool _stopping;
    volatile bool _decoding;
    bool _skipToKeyframe = true;

    public void Start(StreamInfo info)
    {
        int hr;
        try
        {
            hr = Native.BcVideoCreate(info.Width, info.Height, info.Fps, camera?.Handle ?? IntPtr.Zero, out _video);
        }
        catch (DllNotFoundException)
        {
            throw new VideoException(Text.Get(VirtualCamera.MissingMedia() ? "CameraMediaFeaturePack" : "CameraMissingPart"));
        }
        if (unchecked((uint)hr) == 0x80040154) // the H.264 decoder is not there
            throw new VideoException(Text.Get("CameraMediaFeaturePack"));
        if (hr < 0)
            throw new VideoException(Text.Format("DecoderMissing", $"0x{hr:x8}"));
        _worker = new Thread(Work) { IsBackground = true, Name = "decode" };
        _worker.Start();
    }

    public bool Push(VideoFrame frame)
    {
        lock (_lock)
        {
            if (_stopping)
                return true;
            if (_queue.Count >= MaxQueued)
            {
                Log.Info("decoding fell behind; skipping to the next keyframe");
                _queue.Clear();
                _skipToKeyframe = true;
            }
            // Ask for a keyframe only once the decoder could take it; while it is stuck, skip quietly.
            if (_skipToKeyframe && !frame.Keyframe)
                return _queue.Count > 0 || _decoding;
            _skipToKeyframe = false;
            _queue.Enqueue(frame);
        }
        _wake.Set();
        return true;
    }

    public void SetRotation(int degrees) => _rotation = degrees;

    public long FramesDecoded
    {
        get
        {
            lock (_lock)
                return _video == IntPtr.Zero ? 0 : Native.BcVideoFrames(_video);
        }
    }

    void Work()
    {
        var errors = 0;
        while (!_stopping)
        {
            VideoFrame? frame;
            lock (_lock)
                _decoding = _queue.TryDequeue(out frame);
            if (frame is null)
            {
                _wake.WaitOne(100);
                continue;
            }
            var hr = Native.BcVideoPush(_video, frame.Data, frame.Data.Length, frame.PtsUs, _rotation);
            _decoding = false;
            if (hr >= 0)
            {
                errors = 0;
                continue;
            }
            Log.Debug($"decoder rejected a frame: 0x{hr:x8}");
            if (++errors == MaxErrors)
                onError(Text.Format("DecoderFailed", $"0x{hr:x8}"));
        }
    }

    /// <summary>Copies the newest preview picture (PreviewWidth x PreviewHeight BGRA) if it is newer
    /// than <paramref name="seen"/>; returns its number.</summary>
    public long CopyPreview(long seen, IntPtr bgra, int stride)
    {
        lock (_lock)
            return _video == IntPtr.Zero ? seen : Native.BcVideoCopyPreview(_video, seen, bgra, stride);
    }

    /// <summary>The newest output frame as PNG (1280x720), or null before the first one.</summary>
    public byte[]? SnapshotPng()
    {
        var pixels = new byte[VirtualCamera.Width * VirtualCamera.Height * 4];
        lock (_lock)
        {
            if (_video == IntPtr.Zero || Native.BcVideoSnapshot(_video, pixels, VirtualCamera.Width * 4) != 0)
                return null;
        }
        return Png.Encode(VirtualCamera.Width, VirtualCamera.Height, pixels, VirtualCamera.Width * 4);
    }

    public void Dispose()
    {
        _stopping = true;
        _wake.Set();
        _worker?.Join();
        lock (_lock)
        {
            if (_video != IntPtr.Zero)
                Native.BcVideoDestroy(_video);
            _video = IntPtr.Zero;
        }
        // Other apps must not keep seeing the last picture of someone who disconnected.
        camera?.ShowIdle();
    }
}
