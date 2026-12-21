using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using Concentus;
using Concentus.Oggfile;

namespace Tokalot.Desktop.Core;

/**
 * Reads a recording brought into Notes (a WhatsApp voice message, say) as 16 kHz mono floats for the on-device model.
 * Opus in Ogg (what WhatsApp sends) and WAV are read here on every computer; anything else (m4a, mp3…) goes through
 * ffmpeg when it's installed. The same job as the Android app's LocalStt.decode16k.
 */
public static class LocalAudio
{
    public static float[] Decode16k(string path)
    {
        var head = new byte[12];
        using (var f = File.OpenRead(path)) _ = f.Read(head, 0, head.Length);
        if (head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') return Opus(path);
        if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F' && head[8] == 'W') return Wav(path);
        return Ffmpeg(path) ?? throw new IOException("The on-device model can only read this kind of recording (" +
            Path.GetExtension(path) + ") with ffmpeg installed. Opus and WAV work without it.");
    }

    /** Ogg Opus: decoded at 48 kHz mono, then every 3 samples averaged into one. */
    private static float[] Opus(string path)
    {
        using var stream = File.OpenRead(path);
        var decoder = OpusCodecFactory.CreateDecoder(48000, 1);
        var ogg = new OpusOggReadStream(decoder, stream);
        var r = new Resampler(48000);
        while (ogg.HasNextPacket)
        {
            var pcm = ogg.DecodeNextPacket();
            if (pcm == null) continue;
            foreach (var s in pcm) r.Add(s / 32768.0);
        }
        return r.Finish();
    }

    /** 16-bit PCM WAV, any rate and channel count. */
    private static float[] Wav(string path)
    {
        using var br = new BinaryReader(File.OpenRead(path));
        br.ReadBytes(12);
        int channels = 1, rate = 16000, bits = 16;
        while (br.BaseStream.Position + 8 <= br.BaseStream.Length)
        {
            var id = new string(br.ReadChars(4));
            var size = br.ReadInt32();
            if (id == "fmt ")
            {
                var fmt = br.ReadBytes(size);
                channels = Math.Max(1, (int)BitConverter.ToInt16(fmt, 2));
                rate = BitConverter.ToInt32(fmt, 4);
                bits = BitConverter.ToInt16(fmt, 14);
            }
            else if (id == "data")
            {
                if (bits != 16) throw new IOException("Only 16-bit WAV recordings can be read on this computer");
                var r = new Resampler(rate);
                var frames = size / (2 * channels);
                for (var i = 0; i < frames && br.BaseStream.Position + 2 * channels <= br.BaseStream.Length; i++)
                {
                    double sum = 0;
                    for (var c = 0; c < channels; c++) sum += br.ReadInt16();
                    r.Add(sum / channels / 32768.0);
                }
                return r.Finish();
            }
            else br.BaseStream.Seek(size + (size & 1), SeekOrigin.Current);
        }
        throw new IOException("No audio in that recording");
    }

    /** Any other format through ffmpeg on the PATH, or null if it isn't there or fails. */
    private static float[]? Ffmpeg(string path)
    {
        try
        {
            var psi = new ProcessStartInfo("ffmpeg") { RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false, CreateNoWindow = true };
            foreach (var a in new[] { "-nostdin", "-v", "error", "-i", path, "-f", "f32le", "-ac", "1", "-ar", "16000", "-" }) psi.ArgumentList.Add(a);
            using var p = Process.Start(psi);
            if (p == null) return null;
            _ = p.StandardError.ReadToEndAsync(); // drained so a chatty ffmpeg can't block
            using var ms = new MemoryStream();
            p.StandardOutput.BaseStream.CopyTo(ms);
            p.WaitForExit();
            if (p.ExitCode != 0 || ms.Length == 0) return null;
            var bytes = ms.ToArray();
            var outp = new float[bytes.Length / 4];
            Buffer.BlockCopy(bytes, 0, outp, 0, outp.Length * 4);
            return outp;
        }
        catch { return null; }
    }

    /** Down to 16 kHz by averaging the input samples each output sample covers (held when the input is slower). */
    private sealed class Resampler
    {
        private readonly int rate;
        private readonly List<float> output = new();
        private long pos, next = 1;
        private double sum;
        private int n;
        public Resampler(int rate) => this.rate = rate;

        public void Add(double v)
        {
            sum += v; n++; pos++;
            if (pos * 16000 < next * rate) return;
            var avg = (float)(sum / n);
            while (pos * 16000 >= next * rate) { output.Add(avg); next++; }
            sum = 0; n = 0;
        }

        public float[] Finish()
        {
            if (n > 0) output.Add((float)(sum / n));
            return output.ToArray();
        }
    }
}
