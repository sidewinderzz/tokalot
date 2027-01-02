using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.Linq;
using System.Threading.Tasks;
using Avalonia;
using Avalonia.Animation;
using Avalonia.Controls;
using Avalonia.Controls.Primitives;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform;
using Avalonia.Platform.Storage;
using Avalonia.Threading;
using Avalonia.VisualTree;
using Tokalot.Desktop.Core;
using Tokalot.Desktop.Platform;

namespace Tokalot.Desktop.UI;

/**
 * The settings and history window. Closing it leaves Tokalot running in the tray (the menu bar on a Mac).
 * Shared by the Linux and Mac apps; each has its own part of this class (MainWindow.Linux.cs,
 * MainWindow.Mac.cs) with the setup rows and warnings that name its own permissions.
 */
public sealed partial class MainWindow : Window
{
    public enum Page { Home, Dictionary, Style, Snippets, Notes, Settings, Stats }

    public Page CurrentPage { get; private set; } = Page.Home;

    private readonly StackPanel nav = new() { Margin = new Thickness(14, 18, 14, 0) };
    /** Settings, at the bottom of the sidebar. */
    private readonly StackPanel navBottom = new() { Margin = new Thickness(14, 0, 14, 8) };
    /** The Words item's page (Dictionary, Snippets or Style), so it opens where it was left. */
    private Page wordsPage = Page.Dictionary;
    private readonly ScrollViewer scroller = new() { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
    private readonly Border toast;
    private readonly TextBlock toastText;
    private readonly DispatcherTimer toastTimer = new() { Interval = TimeSpan.FromMilliseconds(1700) };
    /** "Note deleted · Undo" along the bottom, and "Back to playing" over a voice note's text. */
    private readonly Border undoBar, followChip;
    private readonly DispatcherTimer undoTimer = new() { Interval = TimeSpan.FromSeconds(6) };
    private readonly TextBox search;
    private readonly Border searchBox;
    /** The Notes search box, kept across redraws so typing isn't interrupted, and what the Notes list shows. */
    private readonly TextBox notesSearch;
    private readonly Border notesSearchBox;
    private NoteFind.Filter notesFilter = new();
    private readonly List<Control> grips = new();
    private StackPanel? historyBox;
    private TextBlock? bannerText;
    /** The theme this window was built with (see onSync). */
    private readonly string shownTheme = Settings.Current.Theme;
    private TextBlock? modelStatus;
    private TextBlock? modelProgress; // under the list in Settings › Offline model
    private int historyLimit = 100, notesLimit = 100;
    private readonly HashSet<long> expanded = new(), showOriginal = new();
    private static string styleTab = "MESSAGING";
    private static bool styleAdvancedOpen;
    private static int? downloadPct;
    private static LocalModel? modelDownloading; // one at a time
    private static string? downloadError;
    private Snippet? editing;
    private bool editingNew;
    private readonly Action onHistory, onPlayer, onNoteImport;
    private readonly Border playerHost = new() { IsVisible = false };
    private readonly DispatcherTimer noteTimer = new() { Interval = TimeSpan.FromMilliseconds(50) };
    private readonly Action<bool> onSync;

    private static Settings S => Settings.Current;

    /** The strip at the top you drag the window by; the minimize and close buttons sit in its right end. */
    private const double CaptionHeight = 32;
    /** Sizes were carried over from the phone app and read large on a monitor, so the whole window is drawn a bit smaller. */
    private static double UiScale = 0.9;
    /**
     * A phone-sized window: one column, the pages' tabs along the bottom, no window buttons, drawn at the phone's own scale so text
     * matches the rest of the screen. On when TOKALOT_COMPACT=1, or (unless it is 0) on a tall screen with no keyboard attached.
     */
    private static bool Compact;
    private const double CompactWidth = 360; // logical px, like an Android phone
    private readonly Grid tabBar = new() { Background = C.Card };

    public MainWindow()
    {
        Title = "Tokalot";
        // Never open larger than the screen: the title strip with Close must stay reachable.
        var area = new Size(double.PositiveInfinity, double.PositiveInfinity);
        try { if (Screens.Primary is { } sc) area = new Size(sc.WorkingArea.Width / sc.Scaling, sc.WorkingArea.Height / sc.Scaling); } catch { }
        var forced = Environment.GetEnvironmentVariable("TOKALOT_COMPACT");
        Compact = !OperatingSystem.IsMacOS() && (forced == "1" || (forced != "0" && !ModelManager.Supported) || (forced != "0" && area.Height >= area.Width * 1.3 && (App.Current.Controller?.NoKeyboard ?? false)));
        if (Compact && double.IsInfinity(area.Width)) area = new Size(1080, 2400); // headless screenshots: a 1080 x 2400 phone
        UiScale = Compact ? Math.Clamp(area.Width / CompactWidth, 1, 4) : 0.9;
        if (Compact) { Width = area.Width; Height = area.Height; MinWidth = 0; MinHeight = 0; }
        else
        {
            Width = Math.Min(1040, area.Width); Height = Math.Min(760, area.Height);
            MinWidth = Math.Min(760, Width); MinHeight = Math.Min(520, Height);
        }
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Background = C.Bg;
        FontFamily = C.Sans;
        try { Icon = new WindowIcon(AssetLoader.Open(new Uri("avares://Tokalot/Assets/icon.png"))); } catch { }
        // No system title bar: the app draws to the top edge. Dragging, resizing and double-click to maximize are done below.
        // A Mac keeps its own window buttons (top left) and edges, with the page drawn up under them.
        if (OperatingSystem.IsMacOS())
        {
            ExtendClientAreaToDecorationsHint = true;
            ExtendClientAreaChromeHints = Avalonia.Platform.ExtendClientAreaChromeHints.PreferSystemChrome;
            ExtendClientAreaTitleBarHeightHint = CaptionHeight * UiScale;
        }
        else SystemDecorations = SystemDecorations.None;

        (searchBox, search) = Ui.Field("", "Search your dictations");
        search.TextChanged += (_, _) =>
        {
            if (wideLayout && CurrentPage == Page.Home && openNoteId == null) { var caret = search.CaretIndex; Render(); search.Focus(); search.CaretIndex = caret; }
            else FillHistory();
        };
        (notesSearchBox, notesSearch) = Ui.Field("", "Search notes: words, titles or tags");
        notesSearch.TextChanged += (_, _) =>
        {
            var q = (notesSearch.Text ?? "").Trim();
            if (q == notesFilter.Query) return;
            notesFilter = notesFilter with { Query = q };
            if (CurrentPage != Page.Notes || openNoteId != null) return;
            // The whole page is drawn again (so wide windows keep their two columns); the box keeps the focus.
            Render();
            notesSearch.Focus();
        };

        toastText = new TextBlock { Foreground = Brushes.White, FontSize = 13.5, FontFamily = C.Sans };
        toast = Ui.Stadium(new Border
        {
            Background = new SolidColorBrush(Color.FromArgb(0xEE, 0x1C, 0x1C, 0x1E)),
            Padding = new Thickness(18, 9, 18, 9), Child = toastText, Opacity = 0, IsHitTestVisible = false,
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(0, 0, 0, 28),
        });
        toastTimer.Tick += (_, _) =>
        {
            toastTimer.Stop();
            toast.Transitions = new Transitions { new DoubleTransition { Property = OpacityProperty, Duration = TimeSpan.FromMilliseconds(250) } };
            toast.Opacity = 0;
        };
        var undo = new TextBlock
        {
            Text = "Undo", Foreground = C.Hex("#6EA8FE"), FontSize = 13.5, FontFamily = C.Sans, FontWeight = FontWeight.SemiBold,
            Margin = new Thickness(18, 0, 0, 0), Cursor = Cursors.Hand, Background = Brushes.Transparent, VerticalAlignment = VerticalAlignment.Center,
        };
        undo.OnClick(UndoDelete, handled: true);
        undoBar = Ui.Stadium(new Border
        {
            Background = new SolidColorBrush(Color.FromArgb(0xEE, 0x1C, 0x1C, 0x1E)), Padding = new Thickness(18, 9, 16, 9), IsVisible = false,
            Child = Ui.Row(new TextBlock { Text = "Note deleted", Foreground = Brushes.White, FontSize = 13.5, FontFamily = C.Sans, VerticalAlignment = VerticalAlignment.Center },
                Ui.Keys(undo, UndoDelete, "Undo")),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(0, 0, 0, 28),
        });
        undoTimer.Tick += (_, _) => CommitDelete();
        followChip = Ui.Stadium(new Border
        {
            Background = C.Text, Padding = new Thickness(14, 7, 16, 7), Cursor = Cursors.Hand, IsVisible = false,
            Child = Ui.Row(Icons.Get("play", 14, C.Card), new TextBlock { Text = "Back to playing", Foreground = C.Card, FontSize = 13.5, FontFamily = C.Sans, Margin = new Thickness(6, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center }),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(0, 0, 0, 16),
            BoxShadow = new BoxShadows(new BoxShadow { Blur = 12, OffsetY = 2, Color = Color.FromArgb(0x40, 0, 0, 0) }),
        });
        followChip.OnClick(NoteFollowAgain, handled: true);
        Ui.Keys(followChip, NoteFollowAgain, "Back to playing");
        // Scrolling by hand (wheel, scroll bar, touch or keys) stops the page following the word being played.
        scroller.AddHandler(PointerWheelChangedEvent, (_, _) => NoteScrolledByHand(), RoutingStrategies.Tunnel, true);
        scroller.AddHandler(PointerPressedEvent, (_, e) => { if (e.Source is Visual v && v.FindAncestorOfType<ScrollBar>(true) != null) NoteScrolledByHand(); }, RoutingStrategies.Tunnel, true);
        scroller.AddHandler(Gestures.ScrollGestureEvent, (_, _) => NoteScrolledByHand(), RoutingStrategies.Bubble, true);
        scroller.AddHandler(KeyDownEvent, (_, e) => { if (e.Key is Key.PageUp or Key.PageDown or Key.Up or Key.Down or Key.Home or Key.End) NoteScrolledByHand(); }, RoutingStrategies.Tunnel, true);

        // Sidebar | content
        var root = new Grid { Background = C.Bg };
        if (Compact)
        {
            root.RowDefinitions.Add(new RowDefinition());
            root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            Grid.SetRow(tabBar, 1);
            root.Children.Add(tabBar);
        }
        else
        {
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(232) });
            root.ColumnDefinitions.Add(new ColumnDefinition());
            root.Children.Add(Sidebar());
        }
        var contentGrid = new Grid { Margin = new Thickness(0, Compact ? 0 : CaptionHeight, 0, 0) };
        contentGrid.RowDefinitions.Add(new RowDefinition());
        contentGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        contentGrid.Children.Add(scroller);
        Grid.SetRow(playerHost, 1);
        contentGrid.Children.Add(playerHost);
        contentGrid.Children.Add(followChip);
        contentGrid.Children.Add(undoBar);
        contentGrid.Children.Add(toast);
        if (!Compact) Grid.SetColumn(contentGrid, 1);
        root.Children.Add(contentGrid);
        if (!Compact)
        {
            var strip = DragStrip();
            Grid.SetColumnSpan(strip, 2);
            root.Children.Add(strip);
        }
        if (!OperatingSystem.IsMacOS() && !Compact)
        {
            var caption = CaptionButtons();
            Grid.SetColumn(caption, 1);
            root.Children.Add(caption);
        }

        // The scaled page, a thin outline in place of the system window border, and the resize edges on top.
        var frame = new Grid();
        frame.Children.Add(new LayoutTransformControl { LayoutTransform = new ScaleTransform(UiScale, UiScale), Child = root });
        frame.Children.Add(new Border { BorderBrush = C.Line, BorderThickness = new Thickness(1), IsHitTestVisible = false });
        if (!OperatingSystem.IsMacOS() && !Compact)
            foreach (var g in ResizeGrips()) { grips.Add(g); frame.Children.Add(g); }
        Content = frame;

        // One dictation changes history a few times in a row; the list is redrawn once for all of them.
        onHistory = () =>
        {
            if (System.Threading.Interlocked.Exchange(ref historyRedrawQueued, 1) == 1) return;
            Dispatcher.UIThread.Post(() =>
            {
                historyRedrawQueued = 0;
                if (CurrentPage == Page.Home && openNoteId == null) FillHistory();
            }, DispatcherPriority.Background);
        };
        onPlayer = () => Dispatcher.UIThread.Post(() => { if (CurrentPage == Page.Home && openNoteId == null) FillHistory(); });
        History.Changed += onHistory;
        Player.Changed += onPlayer;
        Closed += (_, _) => { History.Changed -= onHistory; Player.Changed -= onPlayer; Player.Stop(false); };
        noteTimer.Tick += (_, _) => NoteTick();
        NotePlayer.Changed += NotePlayerChanged;
        Closed += (_, _) => { NotePlayer.Changed -= NotePlayerChanged; NotePlayer.Stop(false); noteTimer.Stop(); CommitDelete(); };
        Activated += (_, _) => Sync.Queue();
        // Coming back from System Settings on a Mac: redraw if a permission changed meanwhile.
        Activated += (_, _) => PlatformActivated();
        // The indicator previews in Settings redraw 60 times a second; they hold still while nobody is looking.
        Activated += (_, _) => FreezePreviews();
        Deactivated += (_, _) => FreezePreviews();
        onSync = changed => Dispatcher.UIThread.Post(() =>
        {
            // The theme may have come in from another device; changing it rebuilds this window.
            if (changed && S.Theme != shownTheme) { App.Current.ApplyTheme(); return; }
            if (changed || CurrentPage is Page.Settings or Page.Stats) Render();
        });
        Sync.Finished += onSync;
        Closed += (_, _) => Sync.Finished -= onSync;
        onNoteImport = () => Dispatcher.UIThread.Post(() => { if (CurrentPage is Page.Notes or Page.Home || (CurrentPage == Page.Settings && settingsPage == ImportsPage)) Render(); });
        NoteImport.Changed += onNoteImport;
        Closed += (_, _) => NoteImport.Changed -= onNoteImport;
        // Seen before the focused control gets the key (WPF's PreviewKeyDown).
        AddHandler(KeyDownEvent, (_, e) =>
        {
            if (e.Key == Key.F && (e.KeyModifiers == KeyModifiers.Control || (OperatingSystem.IsMacOS() && e.KeyModifiers == KeyModifiers.Meta)))
            {
                e.Handled = true;
                if (CurrentPage != Page.Home) Go(Page.Home);
                search.Focus();
            }
            else if (e.Key == Key.Escape && (editing != null || editingNew)) { e.Handled = true; editing = null; editingNew = false; Render(); }
            else if (e.Key == Key.Escape && openNoteId != null) { e.Handled = true; if (noteRenaming) { noteRenaming = false; Render(); } else CloseNote(); }
            else if (e.Key == Key.Escape && CurrentPage == Page.Home && !string.IsNullOrEmpty(search.Text)) { e.Handled = true; search.Text = ""; }
            else if (e.Key == Key.V && (e.KeyModifiers == KeyModifiers.Control || (OperatingSystem.IsMacOS() && e.KeyModifiers == KeyModifiers.Meta))
                && FocusManager?.GetFocusedElement() is not TextBox && CurrentPage is Page.Home or Page.Notes && openNoteId == null)
            {
                e.Handled = true;
                PasteIn();
            }
        }, RoutingStrategies.Tunnel);
        // A WhatsApp chat export, a voice message or copied text dropped on the window goes on Home. A text box takes its own drops.
        DragDrop.SetAllowDrop(this, true);
        AddHandler(DragDrop.DragOverEvent, (_, e) =>
        {
            if ((e.Source as Visual)?.FindAncestorOfType<TextBox>(true) != null) return;
#pragma warning disable CS0618
            e.DragEffects = e.Data.Contains(DataFormats.Files) || e.Data.Contains(DataFormats.Text) ? DragDropEffects.Copy : DragDropEffects.None;
#pragma warning restore CS0618
            e.Handled = true;
        }, RoutingStrategies.Tunnel);
        AddHandler(DragDrop.DropEvent, (_, e) =>
        {
            if ((e.Source as Visual)?.FindAncestorOfType<TextBox>(true) != null) return;
#pragma warning disable CS0618
            e.Handled = TakeDrop(e.Data);
#pragma warning restore CS0618
        }, RoutingStrategies.Tunnel);
        SizeChanged += (_, _) => { if (IsLoaded && IsWide != wideLayout) Render(); };
        Render();
    }

    private int historyRedrawQueued;
    private readonly List<IndicatorView> previews = new();

    private bool PreviewsStill => !IsActive || WindowState == WindowState.Minimized;

    private void FreezePreviews()
    {
        previews.RemoveAll(v => TopLevel.GetTopLevel(v) == null); // pages drawn since
        foreach (var v in previews) v.Frozen = PreviewsStill;
    }

    /**
     * Saves what is typed into a box once typing pauses (or the box loses focus or goes away), rather
     * than on every keystroke: each save rewrites settings.json, and a key also goes to the keyring.
     */
    private static void SaveWhenIdle(TextBox input, Action<string> save)
    {
        var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(600) };
        var dirty = false;
        void Commit()
        {
            timer.Stop();
            if (!dirty) return;
            dirty = false;
            save(input.Text ?? "");
        }
        timer.Tick += (_, _) => Commit();
        input.TextChanged += (_, _) => { dirty = true; timer.Stop(); timer.Start(); };
        input.LostFocus += (_, _) => Commit();
        input.DetachedFromVisualTree += (_, _) => Commit();
    }

    /** The platform's part may react to the window coming to the front (only the Mac's does). */
    partial void PlatformActivated();

    protected override void OnPropertyChanged(AvaloniaPropertyChangedEventArgs change)
    {
        base.OnPropertyChanged(change);
        // A maximized window has no edges to drag.
        if (change.Property == WindowStateProperty)
        {
            foreach (var g in grips) g.IsVisible = WindowState == WindowState.Normal;
            FreezePreviews();
        }
    }

    // ---------- frame ----------

    /** The top strip moves the window when dragged and maximizes it on a double click, like a title bar. */
    private Control DragStrip()
    {
        var strip = new Border { Height = CaptionHeight, VerticalAlignment = VerticalAlignment.Top, Background = Brushes.Transparent };
        strip.PointerPressed += (_, e) =>
        {
            if (!e.GetCurrentPoint(this).Properties.IsLeftButtonPressed) return;
            if (e.ClickCount == 2) WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
            else BeginMoveDrag(e);
        };
        return strip;
    }

    /** Invisible edges and corners that resize the window (the system frame that would do it is switched off). */
    private IEnumerable<Control> ResizeGrips()
    {
        const double edge = 5, corner = 12;
        Control Grip(WindowEdge e, StandardCursorType cursor, HorizontalAlignment h, VerticalAlignment v, double w, double hgt)
        {
            var b = new Border { Background = Brushes.Transparent, HorizontalAlignment = h, VerticalAlignment = v, Width = w, Height = hgt, Cursor = new Cursor(cursor) };
            b.PointerPressed += (_, a) => { if (a.GetCurrentPoint(this).Properties.IsLeftButtonPressed) BeginResizeDrag(e, a); };
            return b;
        }
        yield return Grip(WindowEdge.North, StandardCursorType.TopSide, HorizontalAlignment.Stretch, VerticalAlignment.Top, double.NaN, 4);
        yield return Grip(WindowEdge.South, StandardCursorType.BottomSide, HorizontalAlignment.Stretch, VerticalAlignment.Bottom, double.NaN, edge);
        yield return Grip(WindowEdge.West, StandardCursorType.LeftSide, HorizontalAlignment.Left, VerticalAlignment.Stretch, edge, double.NaN);
        yield return Grip(WindowEdge.East, StandardCursorType.RightSide, HorizontalAlignment.Right, VerticalAlignment.Stretch, edge, double.NaN);
        yield return Grip(WindowEdge.NorthWest, StandardCursorType.TopLeftCorner, HorizontalAlignment.Left, VerticalAlignment.Top, corner, corner);
        yield return Grip(WindowEdge.NorthEast, StandardCursorType.TopRightCorner, HorizontalAlignment.Right, VerticalAlignment.Top, 6, 6);
        yield return Grip(WindowEdge.SouthWest, StandardCursorType.BottomLeftCorner, HorizontalAlignment.Left, VerticalAlignment.Bottom, corner, corner);
        yield return Grip(WindowEdge.SouthEast, StandardCursorType.BottomRightCorner, HorizontalAlignment.Right, VerticalAlignment.Bottom, corner, corner);
    }

    private Control CaptionButtons()
    {
        Border Button(string path, string tip, IBrush hover, IBrush hoverGlyph, Action onClick)
        {
            var glyph = new Avalonia.Controls.Shapes.Path
            {
                Data = Geometry.Parse(path), Stroke = C.Text, StrokeThickness = 1, Width = 10, Height = 10,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
            };
            var b = new Border { Width = 46, Height = CaptionHeight, Background = Brushes.Transparent, Child = glyph };
            ToolTip.SetTip(b, tip);
            b.OnEnter(() => { b.Background = hover; glyph.Stroke = hoverGlyph; });
            b.OnLeave(() => { b.Background = Brushes.Transparent; glyph.Stroke = C.Text; });
            b.OnClick(onClick, handled: true);
            return Ui.Keys(b, onClick, tip);
        }
        var row = Ui.Row(
            Button("M0,5.5 H10", "Minimize", C.Hover, C.Text, () => WindowState = WindowState.Minimized),
            Button("M0,0 L10,10 M10,0 L0,10", "Close", C.Hex("#C42B1C"), Brushes.White, Close));
        row.HorizontalAlignment = HorizontalAlignment.Right;
        row.VerticalAlignment = VerticalAlignment.Top;
        return row;
    }

    private Control Sidebar()
    {
        var logo = new Bars { Width = 34, Height = 34, BarBrush = C.Text, AccentBrush = !C.Dark && S.Accent == 0xFFFFFFFF ? C.Text : C.Argb(S.Accent) };
        var title = new TextBlock { Text = "Tokalot", FontFamily = C.Sans, FontWeight = FontWeight.Bold, FontSize = 23, Foreground = C.Text, Margin = new Thickness(8, 0, 0, 1), VerticalAlignment = VerticalAlignment.Center };
        var head = Ui.Row(logo, title);
        head.Margin = new Thickness(22, 26, 0, 4);

        var dismiss = new Border
        {
            Width = 22, Height = 22, CornerRadius = new CornerRadius(11), Background = Brushes.Transparent, Cursor = Cursors.Hand,
            Child = Icons.Get("close", 14, C.Sub),
        };
        ToolTip.SetTip(dismiss, "Hide this tip");
        var keys = Ui.Row(KeyCap(Host.ShortcutKeys[0]), new TextBlock { Text = "+", FontSize = 14, Foreground = C.Sub, Margin = new Thickness(7, 0, 7, 0), VerticalAlignment = VerticalAlignment.Center }, KeyCap(Host.ShortcutKeys[1]));
        keys.Margin = new Thickness(0, 8, 0, 8);
        var hint = Ui.Card(Ui.Stack(
            Spread(Ui.Text("Hold to talk", 13, C.Sub), dismiss),
            keys,
            Ui.Text("Tap once for hands-free. Esc cancels.", 12.5, C.Sub)), 16);
        hint.Margin = new Thickness(14, 0, 14, 18);
        hint.VerticalAlignment = VerticalAlignment.Bottom;
        if (S.HideShortcutTip || (App.Current.Controller?.NoKeyboard ?? false)) hint.IsVisible = false; // no keyboard, no shortcut to teach
        dismiss.OnEnter(() => dismiss.Background = C.Hover);
        dismiss.OnLeave(() => dismiss.Background = Brushes.Transparent);
        void HideTip() { S.HideShortcutTip = true; S.Save(); hint.IsVisible = false; }
        dismiss.OnClick(HideTip);
        Ui.Keys(dismiss, HideTip, "Hide this tip");

        var g = new Grid();
        g.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        g.RowDefinitions.Add(new RowDefinition());
        g.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        g.Children.Add(head);
        Grid.SetRow(nav, 1);
        g.Children.Add(nav);
        var bottom = new StackPanel();
        bottom.Children.Add(navBottom);
        bottom.Children.Add(hint);
        Grid.SetRow(bottom, 2);
        g.Children.Add(bottom);
        return g;
    }

    private static Border KeyCap(string k) => new()
    {
        Background = C.Field, BorderBrush = C.Pill, BorderThickness = new Thickness(1, 1, 1, 2), CornerRadius = new CornerRadius(7),
        Padding = new Thickness(10, 4, 10, 4), Child = Ui.Text(k, 14, bold: true),
    };

    private void RenderNav()
    {
        nav.Children.Clear();
        navBottom.Children.Clear();
        tabBar.Children.Clear();
        tabBar.ColumnDefinitions.Clear();
        static bool IsWords(Page p) => p is Page.Dictionary or Page.Style or Page.Snippets;
        void Item(Page p, string icon, string label, bool bottom = false)
        {
            var active = p == CurrentPage || (p == Page.Home && CurrentPage == Page.Stats) // word stats open from Home
                || (IsWords(p) && IsWords(CurrentPage));
            if (Compact)
            {
                // A tab along the bottom: the icon over its label, a thumb tall.
                var tab = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
                tab.Children.Add(new Border { Child = Icons.Get(icon, 24, C.Text), HorizontalAlignment = HorizontalAlignment.Center });
                var name = Ui.Text(label, 12, C.Text, bold: active);
                name.HorizontalAlignment = HorizontalAlignment.Center;
                tab.Children.Add(name);
                var t = new Border { Child = tab, CornerRadius = new CornerRadius(16), Padding = new Thickness(0, 9, 0, 8), Margin = new Thickness(4, 6, 4, 8), Background = active ? C.NavActive : Brushes.Transparent, MinHeight = 56 };
                t.OnClick(() => Go(p));
                tabBar.ColumnDefinitions.Add(new ColumnDefinition());
                Grid.SetColumn(t, tabBar.Children.Count);
                tabBar.Children.Add(Ui.Keys(t, () => Go(p), label));
                return;
            }
            var row = Ui.Row(
                Spaced(Icons.Get(icon, 22, C.Text), 0, 0, 12, 0),
                Ui.Text(label, 15, C.Text, bold: active));
            var b = new Border
            {
                Child = row, CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 10, 14, 10), Margin = new Thickness(0, 0, 0, 4),
                Background = active ? C.NavActive : Brushes.Transparent, Cursor = Cursors.Hand,
            };
            b.OnEnter(() => { if (!active) b.Background = C.Hover; });
            b.OnLeave(() => { if (!active) b.Background = Brushes.Transparent; });
            b.OnClick(() => Go(p));
            (bottom ? navBottom : nav).Children.Add(Ui.Keys(b, () => Go(p), label));
        }
        // One item per job, like the phone's tabs: Home, Notes (when on) and Words (Dictionary, Snippets and Style
        // together). Settings sits at the bottom.
        Item(Page.Home, "home", "Home");
        if (S.NotesBeta) Item(Page.Notes, "notes", "Notes");
        Item(wordsPage, "book", "Words");
        Item(Page.Settings, "settings", "Settings", bottom: !Compact);
    }

    /** The chips at the top of Words: Dictionary, Snippets and Style, the three things that shape how Tokalot writes. */
    private void WordsChips(StackPanel col)
    {
        wordsPage = CurrentPage;
        var row = new WrapPanel { Margin = new Thickness(0, 0, 0, 6) };
        foreach (var (p, label) in new[] { (Page.Dictionary, "Dictionary"), (Page.Snippets, "Snippets"), (Page.Style, "Style") })
            row.Children.Add(TagChip(label, () => Go(p), CurrentPage == p));
        col.Children.Add(row);
    }

    /** Full height of the current page (screenshot mode). */
    internal double ExtentHeight => scroller.Extent.Height;

    internal void SetStyleTab(string id) => styleTab = id;

    internal void OpenSnippetEditor(Snippet? s) { editing = s; editingNew = s == null; Render(); }

    public void Go(Page p)
    {
        if (!S.WelcomeDone && WelcomeDue()) { S.WelcomeDone = true; S.Save(); } // clicked away from the welcome: it's skipped
        if (openNoteId != null) { NotePlayer.Stop(false); openNoteId = null; } // the sidebar's Notes goes back to the list too
        if (p != Page.Notes && p != Page.Home) CommitDelete();
        if (p != CurrentPage) scroller.Offset = default;
        CurrentPage = p;
        Render();
    }

    /** Rebuilds the current page, keeping the scroll position. */
    public void Render()
    {
        var offset = scroller.Offset.Y;
        RenderNav();
        if (CurrentPage == Page.Notes && !S.NotesBeta) CurrentPage = Page.Home; // voice notes were switched off (or restored away)
        playerHost.IsVisible = false; // the note page puts it back
        var welcome = WelcomeDue();
        var col = new StackPanel { MaxWidth = !welcome && CurrentPage == Page.Settings ? 1100 : 760, Margin = Compact ? new Thickness(14, 10, 14, 24) : new Thickness(36, 10, 36, 48) };
        if (welcome) BuildWelcome(col);
        else switch (CurrentPage)
        {
            case Page.Home: BuildHome(col); break;
            case Page.Dictionary: WordsChips(col); BuildDictionary(col); break;
            case Page.Style: WordsChips(col); BuildStyle(col); break;
            case Page.Snippets: WordsChips(col); BuildSnippets(col); break;
            case Page.Notes: BuildNotes(col); break;
            case Page.Settings: BuildSettings(col); break;
            case Page.Stats: BuildStats(col); break;
        }
        wideLayout = IsWide;
        scroller.Content = wideLayout && !welcome && CurrentPage != Page.Settings && openNoteId == null ? TwoColumns(col) : StripMarkers(col);
        scroller.UpdateLayout();
        scroller.Offset = new Vector(0, offset);
        NoteChip();
    }

    // ---------- two columns on wide windows ----------

    /** Marks the end of a page's full-width header (title and intro). */
    private sealed class HeaderEnd : Control { }
    /** Marks where the second column starts; pages without one are balanced by section. */
    private sealed class ColBreak : Control { }

    private const double ColumnGap = 32, WideAt = 1180;
    private bool wideLayout;
    /** Screenshot mode sets the width here. */
    internal double? ForcedWidth { get; set; }
    private double WindowWidth => Bounds.Width > 0 ? Bounds.Width : Width;
    private double ContentWidth => Math.Max(0, (ForcedWidth ?? WindowWidth / UiScale) - (Compact ? 28 : 232 + 72 + 20));
    private bool IsWide => !Compact && ContentWidth >= WideAt;

    private static StackPanel StripMarkers(StackPanel col)
    {
        foreach (var m in col.Children.Where(e => e is HeaderEnd or ColBreak).ToList()) col.Children.Remove(m);
        return col;
    }

    /** Rebuilds a one-column page as a header plus two columns. */
    private Control TwoColumns(StackPanel col)
    {
        var items = col.Children.ToList();
        col.Children.Clear();
        var root = new StackPanel { MaxWidth = 1500, Margin = col.Margin };

        int headerEnd = items.FindIndex(e => e is HeaderEnd);
        foreach (var e in items.Take(Math.Max(0, headerEnd))) root.Children.Add(e);
        var body = items.Skip(headerEnd + 1).ToList();
        // Home: the history's days are balanced over the two columns like settings sections.
        if (body.FindIndex(e => e is StackPanel { Tag: "history" }) is var hi and >= 0)
        {
            var h = (StackPanel)body[hi];
            var kids = h.Children.ToList();
            h.Children.Clear();
            body.RemoveAt(hi);
            body.InsertRange(hi, kids);
        }

        var left = new StackPanel();
        var right = new StackPanel();
        var grid = new Grid();
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(ColumnGap) });
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.Children.Add(left);
        Grid.SetColumn(right, 2);
        grid.Children.Add(right);
        root.Children.Add(grid);

        int brk = body.FindIndex(e => e is ColBreak);
        if (brk >= 0)
        {
            foreach (var e in body.Take(brk)) left.Children.Add(e);
            foreach (var e in body.Skip(brk + 1)) right.Children.Add(e);
        }
        else
        {
            // Settings: keep sections whole and in order, filling the left column to about half.
            var groups = new List<List<Control>>();
            foreach (var e in body)
            {
                if (groups.Count == 0 || (e.Tag is string tag && tag.StartsWith("section", StringComparison.Ordinal))) groups.Add(new List<Control>());
                groups[^1].Add(e);
            }
            // Controls only pick up their templates (and so their real height) once they are in the window,
            // so everything goes into the left column first, is measured there, and the rest is moved over.
            foreach (var e in body) left.Children.Add(e);
            scroller.Content = root;
            double colW = (Math.Min(1500, ContentWidth) - ColumnGap) / 2;
            var heights = groups.Select(g => g.Sum(e => { e.Measure(new Size(colW, double.PositiveInfinity)); return e.DesiredSize.Height; })).ToList();
            double total = heights.Sum(), acc = 0;
            for (int i = 0; i < groups.Count; i++)
            {
                if (acc + heights[i] / 2 <= total / 2) { acc += heights[i]; continue; }
                foreach (var e in groups[i]) { left.Children.Remove(e); right.Children.Add(e); }
            }
        }
        // The first item of each column shouldn't carry a big top gap.
        foreach (var c in new[] { left, right })
            if (c.Children.Count > 0 && c.Children[0] is { } f && f.Margin.Top > 8)
                f.Margin = new Thickness(f.Margin.Left, 4, f.Margin.Right, f.Margin.Bottom);
        return root;
    }

    private void Toast(string msg)
    {
        toastText.Text = msg;
        toastTimer.Stop();
        toast.Transitions = new Transitions { new DoubleTransition { Property = OpacityProperty, Duration = TimeSpan.FromMilliseconds(120) } };
        toast.Opacity = 1;
        toastTimer.Start();
    }

    private static void Intro(StackPanel col, string title, string sub)
    {
        col.Children.Add(Ui.Heading(title));
        col.Children.Add(Spaced(Ui.Text(sub, 15, C.Sub), 0, 4, 0, 20));
        col.Children.Add(new HeaderEnd());
    }

    private static T Spaced<T>(T e, double l, double t, double r, double b) where T : Control
    {
        e.Margin = new Thickness(l, t, r, b);
        return e;
    }

    private static void Open(string url)
    {
        try
        {
            if (OperatingSystem.IsLinux() && Sh.Which("xdg-open") is { } x) Sh.Spawn(x, url)?.Dispose();
            else Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
        }
        catch { }
    }

    private static TextBlock Link(string text, Action onClick)
    {
        var t = Ui.Text(text, 14, C.Link);
        t.Cursor = Cursors.Hand;
        t.Background = Brushes.Transparent; // so the gaps between letters take the click too
        t.HorizontalAlignment = HorizontalAlignment.Left;
        t.OnClick(onClick);
        return Ui.Keys(t, onClick, text);
    }

    /** A row that stretches its first child and right-aligns the rest. */
    private static Grid Spread(Control left, params Control[] right)
    {
        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition());
        left.VerticalAlignment = VerticalAlignment.Center;
        g.Children.Add(left);
        for (int i = 0; i < right.Length; i++)
        {
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            Grid.SetColumn(right[i], i + 1);
            right[i].VerticalAlignment = VerticalAlignment.Center;
            right[i].Margin = new Thickness(8, 0, 0, 0);
            g.Children.Add(right[i]);
        }
        return g;
    }

    /** A grey box holding a terminal command, with a button that copies it. */
    private Control Command(string command)
    {
        var text = new SelectableTextBlock
        {
            Text = command, FontFamily = new FontFamily("DejaVu Sans Mono, Liberation Mono, Noto Sans Mono, Menlo, monospace"), FontSize = 12.5,
            Foreground = C.Text, TextWrapping = TextWrapping.Wrap,
        };
        var copy = Ui.Button("Copy", () => { _ = TextInjector.Copy(command); Toast("Copied"); }, icon: "copy");
        return new Border
        {
            Background = C.Field, CornerRadius = new CornerRadius(14), Padding = new Thickness(14, 10, 10, 10), Margin = new Thickness(0, 10, 0, 0),
            Child = Spread(text, copy),
        };
    }

    // ---------- Home ----------

    public static bool SetupComplete => S.CloudSttReady || ModelManager.IsReady;

    public void SetBannerProgress(int pct)
    {
        if (bannerText != null) bannerText.Text = $"Downloading Tokalot {App.Current.UpdateVersion}… {pct}%";
    }

    private void BuildHome(StackPanel col)
    {
        // Something shared in, opened from the list: its page, like a note's.
        if (openNoteId is { } open) { BuildNote(col, open); return; }
        var app = App.Current;
        if (app.UpdateVersion != null)
        {
            var downloading = app.UpdateProgress != null;
            bannerText = Ui.Text(downloading ? $"Downloading Tokalot {app.UpdateVersion}… {app.UpdateProgress}%" : $"Tokalot {app.UpdateVersion} is available", 15);
            bannerText.VerticalAlignment = VerticalAlignment.Center;
            var banner = downloading
                ? Spread(bannerText)
                : Spread(bannerText, Ui.Button("Update", () => _ = app.InstallUpdate(), filled: true));
            col.Children.Add(Spaced(Ui.Card(banner, 14), 0, 0, 0, 14));
        }
        else if (Sync.NewerElsewhere)
        {
            // Another device runs a newer Tokalot that syncs things this one can't: worth updating even before a release shows up here.
            var check = Ui.Button("Check for updates", async () => { await app.CheckForUpdates(); Render(); }, filled: true);
            col.Children.Add(Spaced(Ui.Card(Spread(Ui.Stack(
                Ui.Text("Update Tokalot to sync everything", 15),
                Ui.Text("Another device that shares your sync file has a newer Tokalot. This one keeps syncing what it knows, but settings or history added since then only arrive once it's updated.", 13, C.Sub)),
                check), 14), 0, 0, 0, 14));
        }

        // The permissions this platform needs that aren't in place yet, each naming what to do.
        PlatformWarnings(col);

        WhatsNewCard(col);

        WaitingCards(col, home: true);

        VoiceCards(col);

        if (!SetupComplete)
        {
            var c = Ui.Stack(
                Ui.Heading("Finish setup", 30),
                Spaced(Ui.Text(ModelManager.Supported ? $"Add a Groq API key (free) or download the offline model, and {Host.Shortcut} will start working in any app." : "Add a Groq API key (free) to use the keyboard's Mic key.", 15, C.Sub), 0, 6, 0, 14),
                Ui.Button("Open settings", () => OpenSettingsAt(SetupPage), filled: true));
            col.Children.Add(Spaced(Ui.Card(c, 22), 0, 0, 0, 16));
        }

        // This month at a glance, once there's something to count.
        var wide = IsWide;
        if (History.All().Count > 0)
        {
        var m = Usage.This();
        Control Stat(string value, string label)
        {
            var v = Ui.Heading(value, 32); var l = Ui.Text(label, 13, C.Sub);
            if (wide) { v.TextAlignment = TextAlignment.Center; l.TextAlignment = TextAlignment.Center; }
            return Ui.Stack(v, l);
        }
        var stats = new Grid { Margin = new Thickness(0, 10, 0, 0) };
        for (int i = 0; i < 3; i++) stats.ColumnDefinitions.Add(new ColumnDefinition());
        // Speaking pace: words Whisper heard per minute of recording this month. (Cost lives in Settings > Usage.)
        var now = DateTime.Now;
        var monthStart = new DateTimeOffset(new DateTime(now.Year, now.Month, 1)).ToUnixTimeMilliseconds();
        var spoken = History.All().Where(e => e.Time >= monthStart && e.DurationMs > 0 && e.Raw.Length > 0).ToList();
        var minutes = spoken.Sum(e => e.DurationMs) / 60000.0;
        var pace = minutes > 0 ? Math.Round(spoken.Sum(e => TextTools.WordCount(e.Raw)) / minutes).ToString(CultureInfo.InvariantCulture) : "–";
        var cells = new[] { Stat(Ui.Compact(m.Words), "words"), Stat(m.Dictations.ToString(CultureInfo.InvariantCulture), "dictations"), Stat(pace, "words a minute") };
        for (int i = 0; i < 3; i++) { Grid.SetColumn(cells[i], i); stats.Children.Add(cells[i]); }
        // The month isn't over yet, so say how far in it is.
        var header = $"{now.ToString("MMMM yyyy", CultureInfo.InvariantCulture)} \u00b7 Day {now.Day} of {DateTime.DaysInMonth(now.Year, now.Month)}";
        var headerText = Ui.Text(header.ToUpperInvariant(), 12, C.Sub, bold: true);
        if (wide) headerText.TextAlignment = TextAlignment.Center;
        var statCard = Ui.Stack(headerText, stats);
        // Clean-ups, other devices and all-time totals live on the word stats page; Home keeps just the three numbers.
        var viewStats = Ui.Text("View stats ›", 13, C.Sub);
        if (wide) viewStats.TextAlignment = TextAlignment.Center;
        statCard.Children.Add(Spaced(viewStats, 0, 10, 0, 0));
        var sc = Ui.Card(statCard, 22);
        sc.Cursor = Cursors.Hand;
        sc.OnClick(() => Go(Page.Stats));
        Ui.Keys(sc, () => Go(Page.Stats), "Word stats");
        col.Children.Add(Spaced(sc, 0, 0, 0, 16));
        }

        (searchBox.Parent as Panel)?.Children.Remove(searchBox);
        // Wide window: stats and a compact search across the top, then the days split over two columns.
        searchBox.Width = wide ? 440 : double.NaN;
        searchBox.HorizontalAlignment = wide ? HorizontalAlignment.Right : HorizontalAlignment.Stretch;
        if (!wide) col.Children.Add(new ColBreak());
        col.Children.Add(searchBox);
        if (wide) col.Children.Add(new HeaderEnd());
        historyBox = new StackPanel { Tag = "history" };
        col.Children.Add(historyBox);
        FillHistory();
    }

    private void FillHistory()
    {
        var box = historyBox;
        if (box == null) return;
        // A wide Home spreads the history's days over both columns, so it has to be laid out again as a whole.
        if (wideLayout && box.Parent == null && CurrentPage == Page.Home && openNoteId == null) { Render(); return; }
        box.Children.Clear();
        var q = (search.Text ?? "").Trim();
        // Dictations, and notes kept on Home (things shared in on the phone), newest first.
        var shared = Notes.All().Where(n => n.Home && n.Id != pendingDelete)
            .Select(n => new HomeItem(n.Time, null, n, NoteImport.Get(n.Id)));
        var all = History.All().Select(e => new HomeItem(e.Time, e, null, null)).Concat(shared)
            .OrderByDescending(i => i.Time).ToList();
        var list = q.Length == 0 ? all : all.Where(i => i.Entry is { } e
            ? e.Text.Contains(q, StringComparison.OrdinalIgnoreCase) || e.Raw.Contains(q, StringComparison.OrdinalIgnoreCase) ||
              e.AppLabel.Contains(q, StringComparison.OrdinalIgnoreCase)
            : i.Note!.Text.Contains(q, StringComparison.OrdinalIgnoreCase) || (i.Info?.Title ?? "").Contains(q, StringComparison.OrdinalIgnoreCase) ||
              (i.Info?.Source ?? "").Contains(q, StringComparison.OrdinalIgnoreCase)).ToList();
        if (list.Count == 0)
        {
            box.Children.Add(Spaced(Ui.Text(q.Length == 0 ? "TODAY" : "NO MATCHES", 12, C.Sub, bold: true), 4, 22, 0, 8));
            box.Children.Add(Ui.Card(Ui.Text(q.Length == 0
                ? $"Nothing yet. Click into any text box, hold {Host.Shortcut} and talk. Or drop a voice message, recording or WhatsApp chat on this window to get its text."
                : $"Nothing matches “{q}”.", 16, C.Sub), 24));
            return;
        }
        string lastDay = "";
        StackPanel? group = null;
        foreach (var e in list.Take(historyLimit))
        {
            var day = DayLabel(e.Time);
            if (day != lastDay)
            {
                var dayLabel = Spaced(Ui.Text(day.ToUpperInvariant(), 12, C.Sub, bold: true), 4, 22, 0, 8);
                dayLabel.Tag = "section";
                box.Children.Add(dayLabel);
                group = new StackPanel();
                box.Children.Add(Ui.Card(group));
                lastDay = day;
            }
            else group!.Children.Add(Ui.Divider());
            group!.Children.Add(e.Entry != null ? EntryView(e.Entry) : SharedView(e.Note!, e.Info));
        }
        if (list.Count > historyLimit)
        {
            var more = Ui.Button("Show older", () => { historyLimit += 200; FillHistory(); });
            more.HorizontalAlignment = HorizontalAlignment.Center;
            box.Children.Add(Spaced(more, 0, 20, 0, 0));
        }
    }

    private Control EntryView(Entry e)
    {
        var box = new StackPanel { Margin = new Thickness(22, 18, 22, 16) };
        var open = expanded.Contains(e.Id);
        if (open)
        {
            // Selectable when expanded.
            box.Children.Add(new SelectableTextBlock
            {
                Text = e.Text, Foreground = C.Text, FontSize = 16.5, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap, LineHeight = 16.5 * 1.4,
            });
        }
        else
        {
            var t = Ui.Text(e.Text, 16.5);
            t.MaxLines = 6;
            t.TextTrimming = TextTrimming.CharacterEllipsis;
            t.Cursor = Cursors.Hand;
            t.Background = Brushes.Transparent;
            t.OnClick(() => { expanded.Add(e.Id); FillHistory(); });
            box.Children.Add(t);
        }

        if (showOriginal.Contains(e.Id))
        {
            var orig = new Border
            {
                Background = C.Field, CornerRadius = new CornerRadius(14), Padding = new Thickness(14, 10, 14, 12), Margin = new Thickness(0, 12, 0, 0),
                Child = Ui.Stack(Ui.Text("ORIGINAL", 11, C.Sub, bold: true), new SelectableTextBlock
                {
                    Text = e.Raw, Foreground = C.Sub, FontSize = 14.5, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap, LineHeight = 14.5 * 1.4,
                }),
            };
            box.Children.Add(orig);
        }

        var secs = e.DurationMs / 1000;
        var meta = DateTimeOffset.FromUnixTimeMilliseconds(e.Time).LocalDateTime.ToString("MMM d, h:mm tt", CultureInfo.InvariantCulture);
        if (e.AppLabel.Length > 0) meta += " · " + e.AppLabel;
        if (secs > 0) meta += $" · {secs}s";
        if (e.Cleaned) meta += " · AI";
        box.Children.Add(Spaced(Ui.Text(meta, 13.5, C.Sub), 0, 8, 0, 12));

        var actions = new List<Control> { Ui.Button("Copy", () => { _ = TextInjector.Copy(e.Text); Toast("Copied"); }, icon: "copy") };
        if (e.Pending && AudioStore.Exists(e.Id))
            actions.Insert(0, Ui.Button("Transcribe", () => App.Current.Controller?.Retry(e), filled: true));
        if (AudioStore.Exists(e.Id))
        {
            var playing = Player.PlayingId == e.Id;
            actions.Add(Ui.Button("", () => { if (playing) Player.Stop(); else Player.Play(e.Id); }, filled: playing, icon: playing ? "stop" : "play"));
        }
        if (e.Cleaned && e.Raw.Length > 0 && e.Raw != e.Text)
            actions.Add(Ui.Button("Original", () => { if (!showOriginal.Add(e.Id)) showOriginal.Remove(e.Id); FillHistory(); }, filled: showOriginal.Contains(e.Id)));
        if (open) actions.Add(Ui.Button("Less", () => { expanded.Remove(e.Id); FillHistory(); }));
        // Phone width: the buttons wrap onto a second line instead of running under the menu button.
        Panel row;
        if (Compact) { var wrap = new WrapPanel(); foreach (var a in actions) wrap.Children.Add(a); row = wrap; }
        else row = Ui.Row(actions.ToArray());
        foreach (var a in row.Children) a.Margin = Compact ? new Thickness(0, 0, 8, 8) : new Thickness(0, 0, 8, 0);

        var menu = Ui.Menu();
        // The button marks its click handled, so the menu has to open from the button's own action.
        Border more = null!;
        more = Ui.Button("", () => menu.Open(more), icon: "more");
        var copyOrig = new MenuItem { Header = "Copy original" };
        copyOrig.Click += (_, _) => { _ = TextInjector.Copy(e.Raw.Length > 0 ? e.Raw : e.Text); Toast("Copied"); };
        var del = new MenuItem { Header = "Delete" };
        del.Click += (_, _) =>
        {
            if (Player.PlayingId == e.Id) Player.Stop(false);
            History.Delete(e.Id);
            AudioStore.Delete(e.Id);
        };
        menu.Items.Add(copyOrig);
        if (!e.Pending)
        {
            // Saved to Notes it's a note of its own there (same id, so this one knows), and the dictation stays here.
            var save = new MenuItem { Header = Notes.Has(e.Id) ? "Open in Notes" : "Save to Notes" };
            save.Click += (_, _) => SaveToNotes(e);
            menu.Items.Add(save);
        }
        menu.Items.Add(del);
        more.ContextMenu = menu;
        box.Children.Add(Spread(row, more));
        return box;
    }

    /** One thing in Home's list: a dictation, or a note kept on Home (shared in on the phone) with what's known about it. */
    private sealed record HomeItem(long Time, Entry? Entry, Note? Note, NoteImport.Info? Info);

    /** Files a dictation as a note too, under its own id and time (or opens that note when it's already there). */
    private void SaveToNotes(Entry e)
    {
        if (!Notes.Has(e.Id))
        {
            try { Notes.Add(e.Text, e.Id, e.Time); } catch { Toast("Couldn't save the note"); return; }
            if (!S.NotesBeta) { S.NotesBeta = true; S.Save(); }
            Toast("Saved to Notes");
            RenderNav();
            return;
        }
        if (!S.NotesBeta) { S.NotesBeta = true; S.Save(); }
        CurrentPage = Page.Notes;
        OpenNote(e.Id);
    }

    /** Files a note kept on Home on the Notes page. */
    private void MoveToNotes(long id)
    {
        try { Notes.SetHome(id, false); } catch { Toast("Couldn't move it"); return; }
        if (!S.NotesBeta) { S.NotesBeta = true; S.Save(); }
        Toast("Moved to Notes");
        Render();
    }

    /**
     * Something shared into Tokalot on the phone (a WhatsApp voice message, say), kept on Home with the dictations: its
     * title, the start of its text and where it came from. Clicking it opens its page (Summary, Timeline, the player when
     * the recording is on this computer); Move to Notes files it on the Notes page.
     */
    private Control SharedView(Note n, NoteImport.Info? info)
    {
        var box = new StackPanel { Margin = new Thickness(22, 18, 22, 16) };
        if (info?.Title is { } title)
        {
            var head = Ui.Text(title, 16.5, bold: true);
            head.MaxLines = 2;
            head.TextTrimming = TextTrimming.CharacterEllipsis;
            box.Children.Add(Spaced(head, 0, 0, 0, 4));
        }
        var t = Ui.Text(n.Text.Trim(), 16.5);
        t.MaxLines = 6;
        t.TextTrimming = TextTrimming.CharacterEllipsis;
        t.Cursor = Cursors.Hand;
        t.Background = Brushes.Transparent;
        t.OnClick(() => OpenNote(n.Id));
        box.Children.Add(t);
        var voice = info?.Audio != null || info?.Duration > 0;
        var meta = DateTimeOffset.FromUnixTimeMilliseconds(n.Time).LocalDateTime.ToString("MMM d, h:mm tt", CultureInfo.InvariantCulture);
        meta += " · " + (voice ? "Shared voice message" : "Shared");
        if (info?.Source != null) meta += " from " + info.Source;
        if (info?.Duration > 0) meta += " · " + NoteMedia.Clock(info!.Duration);
        box.Children.Add(Spaced(Ui.Text(meta, 13.5, C.Sub), 0, 8, 0, 12));
        var row = Ui.Row(
            Ui.Button("Open", () => OpenNote(n.Id), filled: true),
            Ui.Button("Move to Notes", () => MoveToNotes(n.Id)),
            Ui.Button("Copy", () => { _ = TextInjector.Copy(n.Text); Toast("Copied"); }, icon: "copy"));
        foreach (var a in row.Children) a.Margin = new Thickness(0, 0, 8, 0);
        var menu = Ui.Menu();
        Border more = null!;
        more = Ui.Button("", () => menu.Open(more), icon: "more");
        var del = new MenuItem { Header = "Delete" };
        del.Click += (_, _) => DeleteNote(n.Id);
        menu.Items.Add(del);
        more.ContextMenu = menu;
        box.Children.Add(Spread(row, more));
        return box;
    }

    private static string Plural(int n, string word) => $"{n} {word}{(n == 1 ? "" : "s")}";

    private static string DayLabel(long t)
    {
        var d = DateTimeOffset.FromUnixTimeMilliseconds(t).LocalDateTime.Date;
        var today = DateTime.Today;
        if (d == today) return "Today";
        if (d == today.AddDays(-1)) return "Yesterday";
        return d.Year == today.Year
            ? d.ToString("dddd, MMM d", CultureInfo.InvariantCulture)
            : d.ToString("MMM d, yyyy", CultureInfo.InvariantCulture);
    }

    // ---------- Dictionary ----------

    // ---------- Word stats (opened from the card on Home) ----------

    private void BuildStats(StackPanel col)
    {
        var b = WordStats.Build();
        col.Children.Add(Spaced(Link("‹ Home", () => Go(Page.Home)), 0, 0, 0, 10));
        var where = b.Devices.Count > 1 ? $" on all {b.Devices.Count} of your devices" : "";
        Intro(col, "Your words", b.Months.Count == 0
            ? "Nothing counted yet. Dictate something and it shows up here."
            : $"Since {b.Since}{where}.");

        Control Stat(string value, string label) => Ui.Stack(Ui.Heading(value, 32), Ui.Text(label, 13, C.Sub));
        var cells = new[]
        {
            Stat(Ui.Compact(b.Words), "words"),
            Stat(Ui.Compact(b.Dictations), "dictations"),
            Stat(b.Dictations > 0 ? (b.Words / b.Dictations).ToString(CultureInfo.InvariantCulture) : "–", "words each"),
        };
        var grid = new Grid { Margin = new Thickness(0, 10, 0, 0) };
        for (int i = 0; i < 3; i++) { grid.ColumnDefinitions.Add(new ColumnDefinition()); Grid.SetColumn(cells[i], i); grid.Children.Add(cells[i]); }
        col.Children.Add(Spaced(Ui.Card(Ui.Stack(Ui.Text("ALL TIME", 12, C.Sub, bold: true), grid), 22), 0, 0, 0, 4));

        if (b.Months.Count > 0)
        {
            Section(col, "Words per month");
            var max = Math.Max(1, b.Months.Max(m => m.Words));
            // The month in progress says so, with where it's heading at the pace so far.
            var today = DateTime.Now;
            var nowKey = today.ToString("yyyy-MM", CultureInfo.InvariantCulture);
            var days = DateTime.DaysInMonth(today.Year, today.Month);
            string MonthSub(WordStats.MonthRow m) => m.Key != nowKey ? $"{m.Dictations} dictations"
                : $"So far, day {today.Day} of {days}" + (WordStats.OnTrack(m.Words, today.Day, days) is { } w ? $" \u00b7 on track for {Ui.Compact(w)}" : "");
            col.Children.Add(Ui.List(b.Months.AsEnumerable().Reverse().Select(m => StatBar(m.Short, m.Words, max, MonthSub(m))).ToArray()));
        }

        col.Children.Add(new ColBreak());
        Section(col, "Highlights");
        var rows = new List<Control>();
        void Fact(string label, string value, string? sub = null)
        {
            if (value.Length == 0) return;
            var texts = Ui.Stack(Ui.Text(label, 15));
            if (sub != null) texts.Children.Add(Ui.Text(sub, 13, C.Sub));
            rows.Add(Spaced(Spread(texts, Ui.Text(value, 15, bold: true)), 20, 13, 20, 13));
        }
        if (b.Best is { } best) Fact("Best month", Ui.Compact(best.Words) + " words", best.Label);
        if (b.Months.Count > 1) Fact("Average month", Ui.Compact(b.Average) + " words", "Not counting this month yet");
        if (b.Words > 0) Fact("Typing it would have taken", WordStats.TypingTime(b.Words), $"At the average typing speed, {WordStats.TypingWpm} words a minute");
        Fact("That's about", WordStats.Equivalent(b.Words));
        if (b.Pace is { } pace) Fact("Speaking pace", $"{Math.Round(pace)} words a minute");
        if (b.Longest > 0)
            Fact("Longest dictation", Plural(b.Longest, "word"), DateTimeOffset.FromUnixTimeMilliseconds(b.LongestAt).LocalDateTime.ToString("MMMM d, yyyy", CultureInfo.InvariantCulture));
        if (b.Days.Days > 0) Fact("Days you dictated", b.Days.Days.ToString(CultureInfo.InvariantCulture),
            $"Longest streak {Plural(b.Days.Best, "day")}" + (b.Days.Current > 1 ? $" · {b.Days.Current} days running now" : ""));
        if (b.BusiestDay is { } day) Fact("Busiest day of the week", day.ToString());
        if (b.Here.Fillers + b.Here.Corrections > 0)
            Fact("Cleaned up", Plural(b.Here.Fillers, "filler word"), $"and {Plural(b.Here.Corrections, "self-correction")}");
        if (b.Here.Local > 0) Fact("Offline dictations", b.Here.Local.ToString(CultureInfo.InvariantCulture));
        if (rows.Count == 0) rows.Add(Spaced(Ui.Text("Highlights show up once you've dictated a few times.", 14, C.Sub), 20, 13, 20, 13));
        col.Children.Add(Ui.List(rows.ToArray()));

        if (b.Apps.Count > 0)
        {
            Section(col, "Where you talk the most");
            var max = Math.Max(1, b.Apps[0].Words);
            col.Children.Add(Ui.List(b.Apps.Select(a => StatBar(a.Label, a.Words, max)).ToArray()));
        }

        if (b.Devices.Count > 1)
        {
            Section(col, "By device");
            var max = Math.Max(1, b.Devices.Max(d => d.Words));
            col.Children.Add(Ui.List(b.Devices.Select(d => StatBar(d.Name.Length > 0 ? d.Name : "Unnamed device", d.Words, max, $"{d.Dictations} dictations")).ToArray()));
        }

        var history = OperatingSystem.IsMacOS() ? "this Mac's history" : "this computer's history";
        col.Children.Add(Spaced(Ui.Text(
            (b.Devices.Count > 1 ? "Words per month and clean-ups count every device that syncs. " : "") +
            (S.SyncFile.Length > 0 && S.SyncHistory ? "Pace, streaks and apps come from the dictation history, synced from your other devices too."
                : $"Pace, streaks and apps come from {history}."), 13, C.Sub), 4, 8, 0, 0));
    }

    /** One row of a bar list: a label, a bar as long as [value] is next to [max], and the number. */
    private static Control StatBar(string label, long value, long max, string? sub = null)
    {
        var bar = new Grid { Height = 8, VerticalAlignment = VerticalAlignment.Center };
        bar.ColumnDefinitions.Add(new ColumnDefinition(new GridLength(Math.Max(value, 0), GridUnitType.Star)));
        bar.ColumnDefinitions.Add(new ColumnDefinition(new GridLength(Math.Max(max - value, 0), GridUnitType.Star)));
        bar.Children.Add(new Border { Background = C.Field, CornerRadius = new CornerRadius(4), [Grid.ColumnSpanProperty] = 2 });
        if (value > 0) bar.Children.Add(new Border { Background = C.Text, CornerRadius = new CornerRadius(4), MinWidth = 8 });
        var texts = Ui.Stack(Ui.Text(label, 15));
        if (sub != null) texts.Children.Add(Ui.Text(sub, 12.5, C.Sub));
        var g = new Grid { Margin = new Thickness(20, 12, 20, 12) };
        g.ColumnDefinitions.Add(new ColumnDefinition(new GridLength(170)));
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition(new GridLength(64)));
        texts.VerticalAlignment = VerticalAlignment.Center;
        g.Children.Add(texts);
        Grid.SetColumn(bar, 1);
        g.Children.Add(bar);
        var n = Ui.Text(Ui.Compact(value), 15, bold: true);
        n.HorizontalAlignment = HorizontalAlignment.Right;
        n.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(n, 2);
        g.Children.Add(n);
        return g;
    }

    private void BuildDictionary(StackPanel col)
    {
        Intro(col, "Dictionary", "Names, places and jargon Tokalot should always spell right. They're given to speech recognition and to the cleanup model as hints.");
        var (box, input) = Ui.Field("", "Add words, separated by commas, e.g. Kubernetes, Nguyen, PostgreSQL", multiLine: true);
        col.Children.Add(box);
        var add = Ui.Button("Add", () =>
        {
            var typed = input.Text ?? "";
            var existing = new HashSet<string>(S.Words.Select(w => w.ToLowerInvariant()));
            var fresh = typed.Split(new[] { ',', '\n', '\r' }).Select(w => w.Trim())
                .Where(w => w.Length > 0 && existing.Add(w.ToLowerInvariant())).ToList();
            if (fresh.Count > 0)
            {
                S.Words.AddRange(fresh);
                S.Save();
                Render();
                Toast($"Added {fresh.Count} {(fresh.Count == 1 ? "word" : "words")}");
            }
            else if (typed.Trim().Length > 0) Toast("Already in your dictionary");
        }, filled: true);
        add.HorizontalAlignment = HorizontalAlignment.Right;
        col.Children.Add(Spaced(add, 0, 10, 0, 16));

        col.Children.Add(new ColBreak());
        if (S.Words.Count == 0)
        {
            col.Children.Add(Ui.Card(Ui.Text("No words yet.", 16, C.Sub), 22));
            return;
        }
        var rows = S.Words.OrderBy(w => w, StringComparer.OrdinalIgnoreCase).Select(w =>
        {
            var remove = Ui.Button("", () => { S.Words.Remove(w); S.Save(); Render(); }, icon: "close");
            remove.BorderThickness = new Thickness(0);
            remove.Background = Brushes.Transparent;
            return (Control)Spaced(Spread(Ui.Text(w, 16), remove), 20, 8, 12, 8);
        }).ToArray();
        col.Children.Add(Ui.List(rows));
    }

    /** Recordings and chats still being transcribed, or that failed: they become notes once they're done. Home shows the ones headed there. */
    private void WaitingCards(StackPanel col, bool home)
    {
        foreach (var w in NoteImport.Waiting().Where(w => w.Home == home))
        {
            if (w.Status == "ask")
            {
                // A long recording waits for the person to pick how (see ImportPopup).
                var wid = w.Id;
                var choose = Ui.Button("Choose how…", () => _ = ImportPopup(wid), filled: true);
                choose.Margin = new Thickness(0, 0, 8, 0);
                col.Children.Add(Spaced(Ui.Card(Ui.Stack(
                    Ui.Text("Transcribe " + (w.Name.Length > 0 ? w.Name : "this recording") + "?", 15.5, bold: true),
                    Spaced(Ui.Text($"About {NoteImport.Hours(w.Duration)} of audio.", 13.5, C.Sub), 0, 2, 0, 10),
                    Ui.Row(choose, Ui.Button("Remove", async () =>
                    {
                        if (!await Ui.Dialog(this, "Remove this recording? It can't be brought back.", "Remove")) return;
                        NoteImport.DeleteMedia(wid);
                        Render();
                    }))), 20), 0, 0, 0, 16));
                AutoPopup(w.Id);
                continue;
            }
            var running = NoteImport.IsRunning(w.Id);
            var status = running ? (w.Progress.Length > 0 ? "Transcribing " + w.Progress + "…" : w.ChatFile != null ? "Reading the chat…" : "Transcribing…")
                : w.Status == "pending" ? "Tokalot closed before this was transcribed."
                : "Couldn't transcribe it: " + NoteImport.PlainError(w.Error);
            var actions = new List<Control>();
            if (!running)
            {
                // Never stuck on a key that stopped working: transcribe it with the on-device model instead (downloaded
                // first if it isn't here yet). The main button when the cloud was what failed.
                var phone = w.ChatFile == null && w.Status == "failed";
                if (phone)
                {
                    var local = Ui.Button("On this computer", () => { NoteImport.SetVia(S, w.Id, "local"); _ = NoteImport.Transcribe(S, w.Id); Render(); }, filled: true);
                    local.Margin = new Thickness(0, 0, 8, 0);
                    actions.Add(local);
                }
                var again = Ui.Button("Try again", () => { if (phone) NoteImport.SetVia(S, w.Id, null); _ = NoteImport.Transcribe(S, w.Id); Render(); }, filled: !phone);
                again.Margin = new Thickness(0, 0, 8, 0);
                actions.Add(again);
                actions.Add(Ui.Button("Remove", async () =>
                {
                    if (!await Ui.Dialog(this, w.ChatFile != null ? "Remove this chat? It can't be brought back." : "Remove this recording? It can't be brought back.", "Remove")) return;
                    NoteImport.DeleteMedia(w.Id);
                    Render();
                }));
            }
            col.Children.Add(Spaced(Ui.Card(Ui.Stack(
                Ui.Text(w.Name.Length > 0 ? w.Name : w.ChatFile != null ? "WhatsApp chat" : "Recording", 15.5, bold: true),
                Spaced(Ui.Text(status, 13.5, running ? C.Sub : C.Warn), 0, 2, 0, actions.Count > 0 ? 10 : 0),
                Ui.Row(actions.ToArray())), 20), 0, 0, 0, 16));
        }
    }

    /** The line under Imports on the list of Settings pages. */
    private (string, bool) ImportsSummary()
    {
        var all = NoteImport.Imports();
        var going = all.Count(i => i.VoiceState == "run" || i.Status == "pending");
        var left = all.Count(i => (i.ChatFile != null && NoteImport.Remaining(i) > 0 && i.VoiceState != "run") || i.Status == "failed");
        if (all.Count == 0) return ("WhatsApp chats and big recordings", false);
        if (going > 0) return ($"{going} transcribing" + (left > 0 ? $" · {left} not finished" : ""), false);
        return left > 0 ? ($"{left} not finished", true) : ("All transcribed", false);
    }

    /**
     * The Imports page: one card per WhatsApp chat (and recording still being transcribed), with how far it got, what
     * transcribes it (changeable mid-way: the next voice message uses the new pick), Pause / Resume / Finish the rest,
     * and Open note. It redraws as voice messages come back. Same page as the Android app.
     */
    private void ImportsSection(StackPanel col)
    {
        col.Children.Add(Spaced(Ui.Text("WhatsApp chats and recordings brought into Tokalot. Pause one, switch what transcribes it, or finish the voice messages one was stopped before.", 13.5, C.Sub), 0, 0, 0, 10));
        // Spending: the limit that asks once more, and this month's estimate.
        var caps = new[] { 0.0, 0.5, 1, 2, 5, 10 };
        string CapLabel(double v) => v <= 0 ? "Never ask again" : "Above " + NoteImport.Money(v);
        var capRow = new WrapPanel();
        foreach (var v in caps)
        {
            var cv = v;
            var b = Ui.Button(CapLabel(v), () => { S.ImportCap = cv; S.Save(); Render(); }, filled: Math.Abs(S.ImportCap - v) < 0.001);
            b.Margin = new Thickness(0, 0, 8, 6);
            capRow.Children.Add(b);
        }
        col.Children.Add(Spaced(Ui.Card(Ui.Stack(
            Ui.Text("Ask again before spending", 15.5, bold: true),
            Spaced(Ui.Text($"{CapLabel(S.ImportCap)} for one import. Big imports always show the cost first.", 13.5, C.Sub), 0, 2, 0, 8),
            capRow,
            Spaced(Ui.Text("This month: " + (NoteImport.MonthSpend(S) ?? "nothing paid yet") + ". An estimate from the audio sent, not your bill; Groq is free on a free key.", 12.5, C.Sub), 0, 4, 0, 0)), 20), 0, 0, 0, 12));
        var all = NoteImport.Imports();
        if (all.Count == 0)
        {
            col.Children.Add(Ui.Text("Nothing yet. Drop a WhatsApp chat export or a recording on Tokalot and it shows here.", 13.5, C.Sub));
            return;
        }
        var openai = S.Key(Catalog.Stt.First(o => o.Id == "OPENAI").Service).Length > 0;
        var groqKey = S.Key(Catalog.Stt.First(o => o.Id == "GROQ").Service).Length > 0;
        foreach (var j in all)
        {
            var chat = j.ChatFile != null;
            var name = j.Name.Length > 0 ? j.Name : chat ? "WhatsApp chat" : j.Title ?? "Recording";
            var left = chat ? NoteImport.Remaining(j) : 0;
            var failed = j.VoiceState == "failed" || j.Status == "failed";
            var state = !chat ? (j.Status == "failed" ? "Stopped: " + NoteImport.PlainError(j.Error) : j.Status == "ask" ? "Waiting for you to choose how" : "Transcribing…")
                : j.VoiceState == "run" ? NoteImport.VoiceStatus(j) + (NoteImport.IsRunning(j.Id) ? "" : " · starting…")
                : j.VoiceState == "paused" ? NoteImport.VoiceStatus(j)
                : j.VoiceState == "failed" ? NoteImport.VoiceStatus(j) + ". Stopped: " + (j.Error.Length > 0 ? j.Error : "unknown error")
                : j.VoiceState == "ask" ? NoteImport.VoiceStatus(j) + " · waiting for you to start it"
                : left > 0 ? NoteImport.VoiceStatus(j) + $" · stopped, {left:N0} not transcribed"
                : $"All {j.VoiceCount:N0} voice messages transcribed";
            var parts = new List<Control>
            {
                Ui.Text(name, 15.5, bold: true),
                Spaced(Ui.Text(state, 13.5, failed ? C.Warn : C.Sub), 0, 2, 0, 0),
            };
            if (chat) parts.Add(Spaced(Ui.Text($"About {NoteImport.Hours(j.VoiceSeconds)} of voice", 13, C.Sub), 0, 2, 0, 0));
            var finished = chat && left == 0 && j.VoiceState is not ("run" or "ask");
            if (!finished)
            {
                // What transcribes it. Changing it while it runs takes effect at the next voice message.
                parts.Add(Spaced(Ui.Text("Transcribe with", 13, C.Sub, bold: true), 0, 10, 0, 4));
                var via = (string?)j.O["voiceVia"];
                var chips = new WrapPanel();
                var settingsName = S.ImportStt is { Length: > 0 } pick ? Catalog.SttById(pick).Label : "Automatic";
                foreach (var (v, label) in new (string?, string)[] { (null, $"Settings ({settingsName})"), ("GROQ", "Groq"), ("OPENAI", "OpenAI"), ("local", "This computer") }.Where(o => ModelManager.Supported || o.Item1 != "local"))
                {
                    var needsKey = (v == "GROQ" && !groqKey) || (v == "OPENAI" && !openai);
                    var chip = TagChip(label, () =>
                    {
                        if (needsKey) { Toast($"Add a {(v == "GROQ" ? "Groq" : "OpenAI")} key in Settings › Speech & AI first"); return; }
                        NoteImport.SetVia(S, j.Id, v);
                        Render();
                    }, via == v);
                    chip.Margin = new Thickness(0, 0, 6, 6);
                    chips.Children.Add(chip);
                }
                parts.Add(chips);
            }
            var buttons = new List<Control>();
            void Add(string label, Action a, bool filled = false) => buttons.Add(Ui.Button(label, () => { a(); Render(); }, filled: filled));
            if (chat)
            {
                if (j.VoiceState == "run") Add("Pause", () => NoteImport.PauseVoice(j.Id));
                else if (j.VoiceState == "paused") Add("Resume", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                else if (j.VoiceState == "failed") Add("Try again", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                else if (j.VoiceState == "ask") { var aid = j.Id; Add("Choose how…", () => _ = ImportPopup(aid), filled: true); }
                else if (left > 0) Add("Finish the rest", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                if (left > 0 && j.VoiceState is "run" or "paused" or "failed" or "ask") Add("Leave the rest out", () => NoteImport.ChooseVoice(S, j.Id, false));
            }
            else if (j.Status == "ask") { var rid = j.Id; Add("Choose how…", () => _ = ImportPopup(rid), filled: true); }
            else if (j.Status == "failed") Add("Try again", () => _ = NoteImport.Transcribe(S, j.Id), filled: true);
            if (j.VoiceState == "failed") Add("On this computer", () => NoteImport.ChooseVoice(S, j.Id, true, "local"));
            else if (!chat && j.Status == "failed") Add("On this computer", () => { NoteImport.SetVia(S, j.Id, "local"); _ = NoteImport.Transcribe(S, j.Id); });
            if (Notes.Has(j.Id)) buttons.Add(Ui.Button("Open note", () => { Go(Page.Notes); OpenNote(j.Id); }));
            if (buttons.Count > 0) parts.Add(Spaced(Wrap(buttons), 0, 10, 0, 0));
            col.Children.Add(Spaced(Ui.Card(Ui.Stack(parts.ToArray()), 20), 0, 0, 0, 12));
        }
    }

    /** Imports whose pop-up already opened by itself, so it opens once; "Choose how…" opens it again. */
    private readonly HashSet<long> importPopupShown = new();

    /**
     * The pop-up before a big import (over 10 minutes of audio, a chat or one recording): every way to do it with its
     * cost and time, starting on the last pick. A paid way above the limit on the Imports page asks once more.
     * Same choices as Android's importPopup and the Windows app.
     */
    private async Task ImportPopup(long id)
    {
        importPopupShown.Add(id);
        if (NoteImport.Get(id) is not { } i) return;
        var ways = NoteImport.Ways(S, i);
        var picked = NoteImport.StartWay(S, ways);
        var chat = i.ChatFile != null;
        var secs = i.VoiceSeconds > 0 ? i.VoiceSeconds : i.Duration;
        var panel = new StackPanel { Margin = new Thickness(0, 8, 0, 0) };
        foreach (var w in ways)
        {
            var price = w.Via == "local" ? "$0" : w.Via == "GROQ" ? "free key" : w.Cost is { } c ? NoteImport.Money(c) : "";
            var rb = new RadioButton
            {
                GroupName = "way" + id, IsChecked = w.Via == picked, Margin = new Thickness(0, 5, 0, 5),
                Content = Ui.Stack(Ui.Text(w.Title + (price.Length > 0 ? "  ·  " + price : ""), 14.5, bold: true), Ui.Text(w.Detail, 12.5, C.Sub)),
            };
            var via = w.Via;
            rb.IsCheckedChanged += (_, _) => { if (rb.IsChecked == true) picked = via; };
            panel.Children.Add(rb);
        }
        var summary = chat ? $"{i.VoiceCount:N0} voice messages, about {NoteImport.Hours(secs)} of audio · {i.Name}" : $"About {NoteImport.Hours(secs)} of audio · {i.Name}";
        if (!await Ui.Dialog(this, summary, "Start", "Later", chat ? "Transcribe the voice messages?" : "Transcribe this recording?", extra: panel)) return;
        if (picked == "keys") { OpenSettingsAt(KeysPage); return; }
        var way = ways.First(w => w.Via == picked);
        if (NoteImport.OverCap(S, way) && !await Ui.Dialog(this,
                $"That's more than your {NoteImport.Money(S.ImportCap)} limit for one import (Settings › Imports)." + (way.Via == "GROQ" ? " On a free Groq key it costs nothing but takes longer." : ""),
                "Go ahead this time", "Cancel", $"This could cost about {NoteImport.Money(way.Cost ?? 0)}")) return;
        NoteImport.Choose(S, id, picked);
        Render();
    }

    /** Opens a big import's pop-up by itself the first time its card shows. */
    private void AutoPopup(long id)
    {
        if (importPopupShown.Contains(id)) return;
        importPopupShown.Add(id);
        Dispatcher.UIThread.Post(() => _ = ImportPopup(id));
    }

    /**
     * WhatsApp chats whose voice messages need something: a big one (over 2 hours of audio) asks first, with what it
     * would take on the person's keys; one being transcribed shows how far it got and any pause; one that stopped says why.
     */
    private void VoiceCards(StackPanel col)
    {
        foreach (var j in NoteImport.VoiceJobs())
        {
            var buttons = new List<Control>();
            void Add(string label, Action a, bool filled = false)
            {
                var b = Ui.Button(label, a, filled: filled);
                b.Margin = new Thickness(0, 0, 8, 0);
                buttons.Add(b);
            }
            string head, body;
            var color = C.Sub;
            if (j.VoiceState == "ask")
            {
                head = "Transcribe the voice messages in " + j.Name + "?";
                body = $"{j.VoiceCount:N0} voice messages, about {NoteImport.Hours(j.VoiceSeconds)} of audio.";
                var id = j.Id;
                Add("Choose how…", () => _ = ImportPopup(id), filled: true);
                Add("Leave them out", () => NoteImport.ChooseVoice(S, j.Id, false));
                AutoPopup(j.Id);
            }
            else if (j.VoiceState == "failed")
            {
                head = j.Name;
                body = NoteImport.VoiceStatus(j) + ". Stopped: " + (j.Error.Length > 0 ? j.Error : "unknown error");
                color = C.Warn;
                Add("On this computer", () => NoteImport.ChooseVoice(S, j.Id, true, "local"), filled: true);
                Add("Try again", () => NoteImport.ChooseVoice(S, j.Id, true));
                Add("Imports", () => OpenSettingsAt(ImportsPage));
            }
            else if (j.VoiceState == "paused")
            {
                head = j.Name;
                body = NoteImport.VoiceStatus(j);
                Add("Resume", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                Add("Imports", () => OpenSettingsAt(ImportsPage));
            }
            else
            {
                head = j.Name;
                body = NoteImport.VoiceStatus(j) + (NoteImport.IsRunning(j.Id) ? "" : " · starting…");
                Add("Pause", () => NoteImport.PauseVoice(j.Id));
                // Waiting out Groq's limit: carry on with the on-device model instead, right now.
                if (j.WaitWhy == "limit" && j.ResumeAt is { } until && until > DateTimeOffset.Now)
                    Add("Use this computer now", () => NoteImport.SetVia(S, j.Id, "local"), filled: true);
                Add("Imports", () => OpenSettingsAt(ImportsPage));
            }
            col.Children.Add(Spaced(Ui.Card(Ui.Stack(
                Ui.Text(head, 15.5, bold: true),
                Spaced(Ui.Text(body, 13.5, color), 0, 2, 0, 10),
                Wrap(buttons)), 20), 0, 0, 0, 16));
        }
    }

    /** Buttons side by side that wrap onto a second line when the window is narrow. */
    private static WrapPanel Wrap(List<Control> buttons)
    {
        var w = new WrapPanel();
        foreach (var b in buttons) { b.Margin = new Thickness(0, 0, 8, 6); w.Children.Add(b); }
        return w;
    }

    // ---------- Notes (beta) ----------

    private void BuildNotes(StackPanel col)
    {
        if (openNoteId is { } open) { BuildNote(col, open); return; }
        Intro(col, "Notes", "Voice notes from your other devices show up here when sync is set up. You can also add a recording, like a WhatsApp voice message saved to this computer, and it's transcribed into a note you can summarize.");
        col.Children.Add(Spaced(Ui.Button("Add a recording or chat", AddRecording, filled: true), 0, 0, 0, 16));
        if (!S.NotesFeedbackDone)
        {
            // The beta asks whether it's worth keeping: a short public form on GitHub, nothing sent from here.
            void Done() { S.NotesFeedbackDone = true; S.Save(); Render(); }
            var useful = Ui.Button("Useful", () => { Open(NotesFeedbackUrl("useful")); Done(); }, filled: true);
            useful.Margin = new Thickness(0, 0, 8, 0);
            var close = CloseButton(Done);
            col.Children.Add(Spaced(Ui.Card(Ui.Stack(
                Spread(Ui.Text("Voice notes are a beta. Worth keeping?", 15.5, bold: true), close),
                Spaced(Ui.Text("Opens a short form on GitHub (a free account is needed). It's public, so your notes aren't in it.", 13.5, C.Sub), 0, 2, 0, 10),
                Ui.Row(useful, Ui.Button("Not for me", () => { Open(NotesFeedbackUrl("not for me")); Done(); }))), 20), 0, 0, 0, 16));
        }
        WaitingCards(col, home: false);
        // Notes kept on Home (shared in on the phone) aren't filed here.
        var notes = Notes.All().Where(n => !n.Home && n.Id != pendingDelete).ToList();
        if (notes.Count == 0)
        {
            col.Children.Add(Ui.Card(Ui.Text(S.SyncFile.Length > 0
                ? "No notes yet. Notes dictated on your phone or another computer show up here after a sync."
                : "No notes yet. Add a recording, or set up sync in Settings to see the notes from your other devices.", 16, C.Sub), 24));
            return;
        }
        // Search, tag chips, the sort menu and dates, then the notes they let through.
        (notesSearchBox.Parent as Panel)?.Children.Remove(notesSearchBox);
        col.Children.Add(Spaced(notesSearchBox, 0, 0, 0, 10));
        var tags = Notes.AllTags(notes);
        if (notesFilter.Tag != null && !tags.Any(t => string.Equals(t, notesFilter.Tag, StringComparison.OrdinalIgnoreCase)))
            notesFilter = notesFilter with { Tag = null }; // its last note lost the tag
        col.Children.Add(Spaced(NotesFilterRow(tags), 0, 0, 0, 4));
        var info = notes.ToDictionary(n => n.Id, n => NoteImport.Get(n.Id));
        var words = NoteFind.Words(notesFilter.Query);
        var shown = NoteFind.Apply(notes.Select(n => new NoteFind.Item(n.Id, n.Time, n.Text, info[n.Id]?.Title, n.Tags ?? new())), notesFilter);
        if (shown.Count == 0)
        {
            var why = notesFilter.Query.Length > 0 ? $"No notes match “{notesFilter.Query}”." : notesFilter.Tag != null ? $"No notes tagged {notesFilter.Tag} then." : "No notes from then.";
            col.Children.Add(Spaced(Ui.Card(Ui.Text(why, 16, C.Sub), 24), 0, 12, 0, 0));
            return;
        }
        if (words.Count > 0) col.Children.Add(Ui.Label(shown.Count == 1 ? "1 note" : $"{shown.Count} notes"));
        // By date: a section per day, so on a wide window the days fill both columns. By title, or searching: one list.
        var byDay = notesFilter.Order != NoteFind.Sort.Title && words.Count == 0;
        string lastDay = "";
        StackPanel? group = null;
        foreach (var n in shown.Take(notesLimit))
        {
            var day = byDay ? DayLabel(n.Time) : "";
            if (group == null || day != lastDay)
            {
                if (byDay)
                {
                    var heading = Spaced(Ui.Text(day.ToUpperInvariant(), 12, C.Sub, bold: true), 4, group == null ? 8 : 22, 0, 8);
                    heading.Tag = "section";
                    col.Children.Add(heading);
                }
                group = new StackPanel();
                col.Children.Add(Spaced(Ui.Card(group), 0, byDay ? 0 : 8, 0, 0));
                lastDay = day;
            }
            else group.Children.Add(Ui.Divider());
            group.Children.Add(NoteRow(n, info[n.Id], words, !byDay));
        }
        if (shown.Count > notesLimit)
        {
            var more = Ui.Button("Show older", () => { notesLimit += 200; Render(); });
            more.HorizontalAlignment = HorizontalAlignment.Center;
            col.Children.Add(Spaced(more, 0, 20, 0, 0));
        }
    }

    /** A tag: a small label in a list row, or (with onClick) a button; selected ones are filled. [quiet]: grey text ("+ Tag"). */
    private static Border TagChip(string label, Action? onClick = null, bool selected = false, bool quiet = false)
    {
        var small = onClick == null;
        var b = Ui.Stadium(new Border
        {
            Background = selected ? C.Text : small ? C.Field : C.Card,
            BorderBrush = selected ? C.Text : C.Pill, BorderThickness = new Thickness(small ? 0 : 1),
            Padding = small ? new Thickness(9, 2, 9, 3) : new Thickness(14, 6, 14, 7), Margin = new Thickness(0, 0, 6, 6),
            Child = Ui.Text(label, small ? 12.5 : 14, selected ? C.Card : quiet ? C.Sub : C.Text),
            HorizontalAlignment = HorizontalAlignment.Left,
        });
        if (onClick == null) return b;
        b.Cursor = Cursors.Hand;
        b.OnEnter(() => b.Opacity = 0.82);
        b.OnLeave(() => b.Opacity = 1);
        b.OnClick(onClick, handled: true);
        return Ui.Keys(b, onClick, label);
    }

    /** "All" and a chip per tag, a chip for the dates when a range is on, and the sort menu (with the dates) at the end. */
    private Control NotesFilterRow(List<string> tags)
    {
        var row = new WrapPanel();
        bool Is(string t) => string.Equals(t, notesFilter.Tag, StringComparison.OrdinalIgnoreCase);
        if (tags.Count > 0)
        {
            row.Children.Add(TagChip("All", () => { notesFilter = notesFilter with { Tag = null }; Render(); }, notesFilter.Tag == null));
            foreach (var t in tags)
                row.Children.Add(TagChip(t, () => { notesFilter = notesFilter with { Tag = Is(t) ? null : t }; Render(); }, Is(t)));
        }
        if (notesFilter.From > 0)
            row.Children.Add(TagChip(RangeLabel() + "  ✕", () => { notesFilter = notesFilter with { From = 0, To = 0 }; Render(); }, true));
        var menu = Ui.Menu();
        foreach (var o in Enum.GetValues<NoteFind.Sort>())
        {
            var item = new MenuItem { Header = NoteFind.Label(o), ToggleType = MenuItemToggleType.Radio, IsChecked = notesFilter.Order == o };
            item.Click += (_, _) => { notesFilter = notesFilter with { Order = o }; Render(); };
            menu.Items.Add(item);
        }
        menu.Items.Add(new Separator());
        var dates = new MenuItem { Header = "Show dates" };
        foreach (var (label, from, to) in DateRanges())
        {
            var item = new MenuItem { Header = label, ToggleType = MenuItemToggleType.Radio, IsChecked = notesFilter.From == from && notesFilter.To == to };
            item.Click += (_, _) => { notesFilter = notesFilter with { From = from, To = to }; Render(); };
            dates.Items.Add(item);
        }
        var pick = new MenuItem { Header = "Pick a day…" };
        pick.Click += (_, _) => PickDay();
        dates.Items.Add(pick);
        menu.Items.Add(dates);
        Border sort = null!;
        sort = TagChip(NoteFind.Label(notesFilter.Order).Replace(" first", "") + " ▾", () => menu.Open(sort));
        sort.ContextMenu = menu;
        Avalonia.Automation.AutomationProperties.SetName(sort, "Sort: " + NoteFind.Label(notesFilter.Order));
        row.Children.Add(sort);
        return row;
    }

    /** The quick date ranges, in unix ms (the end is the start of the day after). */
    private static List<(string Label, long From, long To)> DateRanges()
    {
        static long Ms(DateTime d) => new DateTimeOffset(d).ToUnixTimeMilliseconds();
        var today = DateTime.Today;
        var tomorrow = Ms(today.AddDays(1));
        return new()
        {
            ("Any time", 0, 0),
            ("Today", Ms(today), tomorrow),
            ("Yesterday", Ms(today.AddDays(-1)), Ms(today)),
            ("Last 7 days", Ms(today.AddDays(-6)), tomorrow),
            ("Last 30 days", Ms(today.AddDays(-29)), tomorrow),
            ("This month", Ms(new DateTime(today.Year, today.Month, 1)), tomorrow),
        };
    }

    private async void PickDay()
    {
        var cal = new Avalonia.Controls.Calendar { SelectionMode = CalendarSelectionMode.SingleDate, DisplayDateEnd = DateTime.Today, Margin = new Thickness(0, 4, 0, 0) };
        if (!await Ui.Dialog(this, "", "Show", title: "Show notes from", extra: cal) || cal.SelectedDate is not { } day) return;
        notesFilter = notesFilter with
        {
            From = new DateTimeOffset(day.Date).ToUnixTimeMilliseconds(), To = new DateTimeOffset(day.Date.AddDays(1)).ToUnixTimeMilliseconds(),
        };
        Render();
    }

    private string RangeLabel()
    {
        static string Day(long t) => DateTimeOffset.FromUnixTimeMilliseconds(t).LocalDateTime.ToString("MMM d", CultureInfo.InvariantCulture);
        var a = Day(notesFilter.From);
        var b = Day(notesFilter.To - 1);
        return a == b ? a : a + " – " + b;
    }

    /** Back to the Notes list showing only the notes tagged [tag]. */
    private void ShowTag(string tag)
    {
        notesFilter = notesFilter with { Tag = tag };
        if (openNoteId != null) CloseNote(); else Render();
    }

    /** Picks note [id]'s tags: every tag already used, filled when the note has it, and a box for a new one. */
    private async void EditTags(long id)
    {
        var all = Notes.All();
        var mine = all.FirstOrDefault(n => n.Id == id)?.Tags ?? new();
        var picked = new HashSet<string>(mine, StringComparer.OrdinalIgnoreCase);
        var known = Notes.AllTags(all);
        var chips = new WrapPanel { Margin = new Thickness(0, 4, 0, 0) };
        void Fill()
        {
            chips.Children.Clear();
            foreach (var t in known)
                chips.Children.Add(TagChip(t, () => { if (!picked.Remove(t)) picked.Add(t); Fill(); }, picked.Contains(t)));
        }
        Fill();
        var (box, input) = Ui.Field("", "New tag, like Farm, Shop or Ideas");
        void AddTyped()
        {
            if (Notes.CleanTags(new[] { input.Text ?? "" }).FirstOrDefault() is not { } t) return;
            var same = known.FirstOrDefault(k => string.Equals(k, t, StringComparison.OrdinalIgnoreCase));
            if (same == null) { known.Add(t); known = Notes.CleanTags(known); same = t; }
            picked.Add(same);
            input.Text = "";
            Fill();
        }
        input.KeyDown += (_, e) => { if (e.Key == Key.Enter) { e.Handled = true; AddTyped(); } };
        var add = Ui.Button("Add", AddTyped);
        add.Margin = new Thickness(8, 0, 0, 0);
        var line = new Grid { Margin = new Thickness(0, 10, 0, 0) };
        line.ColumnDefinitions.Add(new ColumnDefinition(1, GridUnitType.Star));
        line.ColumnDefinitions.Add(new ColumnDefinition(GridLength.Auto));
        line.Children.Add(box);
        Grid.SetColumn(add, 1);
        line.Children.Add(add);
        var body = Ui.Stack(chips, line);
        if (known.Count == 0) body.Children.Insert(0, Ui.Text("No tags yet. Type one below.", 14, C.Sub));
        if (!await Ui.Dialog(this, "", "Save", title: "Tags", extra: body)) return;
        AddTyped(); // typed but not added yet: meant to be
        var tags = Notes.CleanTags(picked);
        if (!tags.SequenceEqual(Notes.CleanTags(mine)))
            try { Notes.SetTags(id, tags); } catch { Toast("Couldn't save the tags"); }
        Render();
    }

    /** The highlight for searched-for words: the accent, see-through. */
    private static IBrush HitBrush
    {
        get
        {
            var c = Accent is ISolidColorBrush b ? b.Color : Color.FromRgb(0x6E, 0xA8, 0xFE);
            return new SolidColorBrush(Color.FromArgb(0x50, c.R, c.G, c.B));
        }
    }

    /** Puts [s] in [t], with the words searched for marked. */
    private static T Marked<T>(T t, string s, List<string> words) where T : TextBlock
    {
        var inlines = new Avalonia.Controls.Documents.InlineCollection();
        foreach (var (text, hit) in NoteFind.Pieces(s, words))
        {
            var run = new Avalonia.Controls.Documents.Run(text);
            if (hit) { run.Background = HitBrush; run.FontWeight = FontWeight.SemiBold; }
            inlines.Add(run);
        }
        t.Text = null;
        t.Inlines = inlines;
        return t;
    }

    private async void AddRecording()
    {
        try
        {
            var files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
            {
                Title = "Add a recording or chat", AllowMultiple = true,
                FileTypeFilter = new[]
                {
                    new FilePickerFileType("Recordings and WhatsApp chats") { Patterns = NoteImport.Extensions.Concat(new[] { ".zip", ".txt" }).Select(e => "*" + e).ToArray() },
                    FilePickerFileTypes.All,
                },
            });
            if (files.Count == 0) return;
            AddFiles(files.Select(f => f.TryGetLocalPath()).ToList(), home: false);
        }
        catch (Exception e) { await Ui.Dialog(this, "Couldn't open the file chooser: " + e.Message, cancel: null); }
    }

    /**
     * Files added, dropped or pasted in: a WhatsApp chat export (.zip or .txt) becomes a note on Home, a recording is
     * transcribed. [home]: dropped or pasted, so recordings go on Home too, like something shared in on the phone.
     */
    private void AddFiles(IReadOnlyCollection<string?> files, bool home)
    {
        var chats = 0;
        var added = files.Count(f =>
        {
            if (f == null) return false;
            if (WhatsAppChat.IsChatFile(f)) { var ok = NoteImport.AddChat(S, f); if (ok) chats++; return ok; }
            return NoteImport.Extensions.Contains(System.IO.Path.GetExtension(f).ToLowerInvariant()) && NoteImport.AddRecording(S, f, home);
        });
        if (added < files.Count) Toast(added == 0 ? "Tokalot can't read that file" : "Some files couldn't be read");
        else if (chats > 0 && CurrentPage != Page.Home) Toast("The chat is on Home");
        Render();
    }

    /** Text dropped or pasted in (a message copied from WhatsApp, say): a note on Home. */
    private void AddDroppedText(string text)
    {
        if (NoteImport.AddText(text) == null) return;
        if (CurrentPage != Page.Home) Toast("Added to Home");
        Render();
    }

#pragma warning disable CS0618 // Avalonia 11.3's older drag-and-drop and clipboard calls, still the ones that work everywhere
    /** A drop on the window: files (a chat export, a voice message) or text, such as a copied message. */
    private bool TakeDrop(IDataObject data)
    {
        if (data.GetFiles() is { } items && items.Any())
        {
            AddFiles(items.Select(i => i.TryGetLocalPath()).ToList(), home: true);
            return true;
        }
        if (data.GetText() is { } text && text.Trim().Length > 0) { AddDroppedText(text); return true; }
        return false;
    }

    /** Ctrl+V (⌘V on a Mac) outside a text box on Home or Notes: the same as a drop. */
    private async void PasteIn()
    {
        try
        {
            if (Clipboard is not { } cb) return;
            if (await cb.GetDataAsync(DataFormats.Files) is IEnumerable<IStorageItem> items && items.Any())
            {
                AddFiles(items.Select(i => i.TryGetLocalPath()).ToList(), home: true);
                return;
            }
            if (await cb.GetTextAsync() is { } text && text.Trim().Length > 0) AddDroppedText(text);
        }
        catch { }
    }
#pragma warning restore CS0618

    /**
     * The beta's feedback form on GitHub (.github/ISSUE_TEMPLATE/voice-notes-feedback.yml), with the vote in the
     * title and the app and system filled in. Nothing else about the computer or the notes is sent.
     */
    private static string NotesFeedbackUrl(string vote) =>
        Updater.RepoUrl + "/issues/new?template=voice-notes-feedback.yml&title=" + Uri.EscapeDataString("[Voice notes] " + vote) +
        "&app=" + Uri.EscapeDataString($"Tokalot {Updater.CurrentVersion} on {Host.Name} {Environment.OSVersion.Version}");

    /** Per note: what's being asked for (a summary or the timeline) right now, and the last error. */
    private readonly Dictionary<long, string> noteBusy = new(), noteError = new();

    private async void RunNote(long id, string what, Func<Task> work)
    {
        if (noteBusy.ContainsKey(id)) return;
        noteBusy[id] = what;
        noteError.Remove(id);
        Render();
        try { await work(); }
        catch (Exception e) { noteError[id] = e.Message; }
        noteBusy.Remove(id);
        if (CurrentPage == Page.Notes) Render();
    }

    /** A small round ✕. */
    private static Border CloseButton(Action onClose)
    {
        var close = new Border
        {
            Width = 26, Height = 26, CornerRadius = new CornerRadius(13), Background = Brushes.Transparent, Cursor = Cursors.Hand,
            Child = Icons.Get("close", 15, C.Sub),
        };
        ToolTip.SetTip(close, "Close");
        close.OnEnter(() => close.Background = C.Hover);
        close.OnLeave(() => close.Background = Brushes.Transparent);
        close.OnClick(onClose);
        return Ui.Keys(close, onClose, "Close");
    }

    /** Three grey bars that gently pulse while the AI writes a summary or the timeline. */
    private static Control Skeleton()
    {
        var box = new StackPanel { Margin = new Thickness(0, 6, 0, 0) };
        foreach (var w in new[] { 1.0, 0.82, 0.58 })
        {
            var g = new Grid { Margin = new Thickness(0, 0, 0, 10) };
            g.ColumnDefinitions.Add(new ColumnDefinition(w, GridUnitType.Star));
            g.ColumnDefinitions.Add(new ColumnDefinition(1 - w, GridUnitType.Star));
            g.Children.Add(new Border { Height = 12, CornerRadius = new CornerRadius(6), Background = C.Pill });
            box.Children.Add(g);
        }
        // Fades between full and a third about once a second, only while it's on screen.
        var pulse = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(40) };
        var start = DateTime.UtcNow;
        pulse.Tick += (_, _) => box.Opacity = 0.675 + 0.325 * Math.Cos((DateTime.UtcNow - start).TotalSeconds * Math.PI / 0.9);
        box.AttachedToVisualTree += (_, _) => pulse.Start();
        box.DetachedFromVisualTree += (_, _) => pulse.Stop();
        return box;
    }

    private static SelectableTextBlock Selectable(string text, double size) => new()
    {
        Text = text, Foreground = C.Text, FontSize = size, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap,
    };

    /**
     * One note in the list: its name as the heading (its title, or its first line when it has none) with the time at the
     * end, and one quiet line under it (voice note and length, where it came from, tags). While searching, the bit that
     * matched shows under the name too. Clicking it opens the note.
     */
    private Control NoteRow(NoteFind.Item n, NoteImport.Info? info, List<string> words, bool withDate)
    {
        var voice = info?.Audio != null;
        var snip = words.Count > 0 ? NoteFind.Snippet(n.Text, words) : null;
        var name = Marked(Ui.Text("", 16, bold: n.Title != null), NoteName(n.Title, n.Text), words);
        name.MaxLines = 1;
        name.TextTrimming = TextTrimming.CharacterEllipsis;
        var time = Ui.Text(DateTimeOffset.FromUnixTimeMilliseconds(n.Time).LocalDateTime.ToString(withDate ? "MMM d" : "h:mm tt", CultureInfo.InvariantCulture), 13, C.Sub);
        time.Margin = new Thickness(12, 0, 0, 0);
        time.VerticalAlignment = VerticalAlignment.Center;
        var lines = Ui.Stack(Spread(name, time));
        if (snip != null)
        {
            var found = Marked(Ui.Text("", 14, C.Sub), snip, words);
            found.MaxLines = 2;
            found.TextTrimming = TextTrimming.CharacterEllipsis;
            lines.Children.Add(Spaced(found, 0, 2, 0, 0));
        }
        var parts = new List<string>();
        if (voice) parts.Add("voice note" + (info!.Duration > 0 ? " " + NoteMedia.Clock(info.Duration) : ""));
        if (info?.Source != null) parts.Add("from " + info.Source);
        if (n.Tags.Count > 0) parts.Add(string.Join(", ", n.Tags));
        if (parts.Count > 0)
        {
            var metaRow = Ui.Row();
            if (voice) metaRow.Children.Add(Spaced(Icons.Get("play", 13, C.Sub), 0, 0, 4, 0));
            var meta = Ui.Text(string.Join(" · ", parts), 13, C.Sub);
            meta.MaxLines = 1;
            meta.TextTrimming = TextTrimming.CharacterEllipsis;
            metaRow.Children.Add(meta);
            lines.Children.Add(Spaced(metaRow, 0, 3, 0, 0));
        }
        var row = new Border
        {
            Padding = new Thickness(16, 10, 16, 10), Margin = new Thickness(6, 3, 6, 3), CornerRadius = new CornerRadius(18),
            Background = Brushes.Transparent, Cursor = Cursors.Hand, Child = lines,
        };
        row.OnEnter(() => row.Background = C.Hover);
        row.OnLeave(() => row.Background = Brushes.Transparent);
        var find = notesFilter.Query;
        row.OnClick(() => OpenNote(n.Id, find));
        // Untitled notes get a title from the AI in the background, a few at a time, so the list reads as names. Only with
        // AI cleanup on (the notes' words already go to it); each note is asked once per window.
        if (n.Title == null && info?.TitleOff != true && n.Text.Trim().Length >= 40 && S.Cleanup != "OFF" && listTitling < 3 && titleTried.Add(n.Id))
            ListTitle(n.Id, n.Text);
        return Ui.Keys(row, () => OpenNote(n.Id, find), "Open note: " + NoteName(n.Title, n.Text));
    }

    /** A note's name in a list: its title, or else its first line (cut at 80 characters). */
    private static string NoteName(string? title, string text)
    {
        if (!string.IsNullOrWhiteSpace(title)) return title;
        var first = text.Trim().Split('\n')[0].Trim();
        if (first.Length > 80) first = first[..79].TrimEnd() + "…";
        return first.Length > 0 ? first : "Empty note";
    }

    // ---------- one note ----------

    private long? openNoteId;
    private bool noteSummaryShown, noteTimelineShown;
    private string? noteFile;
    private List<NoteMedia.Word> noteWords = new();
    private List<NoteMedia.Cut>? noteSilence;
    private List<NoteMedia.Cut> noteCuts = new();
    private double noteDuration;
    private readonly List<Avalonia.Controls.Documents.Run> noteRuns = new();
    private int[] noteStarts = Array.Empty<int>();
    private int noteLit = -1;
    private Slider? noteSlider;
    private TextBlock? noteElapsed, noteLeft, noteText;
    private bool noteSliderSetting;
    /** Jumping over silence restarts the player part way in, which needs ffplay or mpv. */
    private bool noteCanSeek;
    /** The timeline's points (time, the bar beside it, its text), to mark the one being played. */
    private readonly List<(double Time, Border Bar, TextBlock Text)> noteMarks = new();
    private int noteMarkLit = -1;
    /** Whether the page scrolls along with the word being played; scrolling by hand turns it off. */
    private bool noteFollow = true;
    private double? noteScrollTo;
    private Control? noteHint;
    private bool noteRenaming;
    private string noteRenameText = "";
    /** Notes a title was already asked for this session, so a failure isn't retried on every redraw. */
    private readonly HashSet<long> titleTried = new();
    /** The note hidden by Delete, until Undo brings it back or the bar goes and it's deleted for real. */
    private long? pendingDelete;

    private static IBrush Accent => !C.Dark && S.Accent == 0xFFFFFFFF ? C.Text : C.Argb(S.Accent);

    /** The words of the search a note was opened from, marked on its page. */
    private string noteFind = "";

    private void OpenNote(long id, string find = "")
    {
        openNoteId = id;
        noteFind = find;
        noteSummaryShown = noteTimelineShown = noteRenaming = false;
        noteSilence = null;
        noteResumeAt = 0;
        noteFollow = true;
        noteScrollTo = null;
        NotePlayer.Stop(false);
        scroller.Offset = default;
        Render();
    }

    private void CloseNote()
    {
        NotePlayer.Stop(false);
        noteTimer.Stop();
        openNoteId = null;
        noteRenaming = false;
        noteScrollTo = null;
        Render();
    }

    /** Hides the note at once; it's deleted when the "Note deleted · Undo" bar goes, unless Undo is clicked. */
    private void DeleteNote(long id)
    {
        CommitDelete();
        pendingDelete = id;
        undoBar.IsVisible = true;
        undoTimer.Start();
        CloseNote();
    }

    /** Deletes the hidden note for real: the bar ran out, another note was deleted, or the Notes page was left. */
    private void CommitDelete()
    {
        undoTimer.Stop();
        undoBar.IsVisible = false;
        if (pendingDelete is not { } id) return;
        pendingDelete = null;
        Notes.Delete(id);
    }

    private void UndoDelete()
    {
        undoTimer.Stop();
        undoBar.IsVisible = false;
        if (pendingDelete == null) return;
        pendingDelete = null;
        Render();
    }

    private async void MakeTitle(long id, string text)
    {
        if (await NoteImport.MakeTitle(S, id, text) != null && CurrentPage is Page.Notes or Page.Home) Render();
    }

    /** Titles being made for the list right now. */
    private int listTitling;

    private async void ListTitle(long id, string text)
    {
        listTitling++;
        string? made = null;
        try { made = await NoteImport.MakeTitle(S, id, text); } catch { }
        finally { listTitling--; }
        if (made != null && CurrentPage == Page.Notes && openNoteId == null) Render();
    }

    /** Summary and Timeline: quiet outline pills with an icon, filled while their card is open. */
    private static Border NotePill(string icon, string label, bool open, Action onClick)
    {
        var fg = open ? C.Card : C.Text;
        var b = Ui.Stadium(new Border
        {
            Background = open ? C.Text : Brushes.Transparent, BorderBrush = open ? C.Text : C.Line, BorderThickness = new Thickness(1),
            Height = 32, Padding = new Thickness(11, 0, 14, 0), Cursor = Cursors.Hand, HorizontalAlignment = HorizontalAlignment.Left,
            Child = Ui.Row(Spaced(Icons.Get(icon, 15, fg), 0, 0, 6, 0),
                new TextBlock { Text = label, FontSize = 13.5, Foreground = fg, FontFamily = C.Sans, VerticalAlignment = VerticalAlignment.Center }),
        });
        b.OnEnter(() => b.Opacity = 0.82);
        b.OnLeave(() => b.Opacity = 1);
        b.OnClick(onClick, handled: true);
        return Ui.Keys(b, onClick, label);
    }

    /**
     * The note page, laid out like the phone's: the title, then the text (a voice note's words can be clicked to
     * play from there), Summary and Timeline as small buttons above it that open below them, the rest in the ⋮
     * menu, and a slim player along the bottom of the window.
     */
    private void BuildNote(StackPanel col, long id)
    {
        var back = Ui.Button(CurrentPage == Page.Home ? "Home" : "Notes", CloseNote, icon: "back");
        var note = id == pendingDelete ? null : Notes.All().FirstOrDefault(x => x.Id == id);
        if (note == null)
        {
            col.Children.Add(back);
            col.Children.Add(Spaced(Ui.Text("This note was deleted.", 16, C.Sub), 4, 16, 0, 0));
            return;
        }
        var info = NoteImport.Get(id);
        var file = NoteImport.AudioFile(id);
        noteWords = info?.Words ?? new();
        noteDuration = info?.Duration ?? 0;
        var voice = file != null && noteWords.Count > 0;
        noteFile = voice ? file : null;
        noteCanSeek = voice && NotePlayer.CanSeek;
        if (voice && noteSilence == null)
        {
            noteSilence = info!.Silence;
            if (noteSilence == null)
            {
                noteSilence = new();
                var words = noteWords; var duration = noteDuration;
                Task.Run(() =>
                {
                    var found = NotePlayer.FindSilence(file!, words, duration);
                    if (found == null) return;
                    NoteImport.Update(id, o =>
                    {
                        o["silenceV"] = NoteImport.Info.SilenceV;
                        o["silence"] = new System.Text.Json.Nodes.JsonArray(
                            found.Select(c => (System.Text.Json.Nodes.JsonNode)new System.Text.Json.Nodes.JsonArray(c.Start, c.End)).ToArray());
                    });
                    Dispatcher.UIThread.Post(() => { if (openNoteId == id) { noteSilence = found; NoteRecut(); } });
                });
            }
        }
        NoteRecut();
        // A short title from the AI, made once in the background; quietly nothing without a key or on failure.
        if (info?.Title == null && info?.TitleOff != true && note.Text.Trim().Length >= 40 && titleTried.Add(id)) MakeTitle(id, note.Text);

        // The ⋮ menu: what's set once and left alone, and the rarer actions.
        var menu = Ui.Menu();
        Border more = null!;
        more = Ui.Button("", () => menu.Open(more), icon: "more");
        var rename = new MenuItem { Header = "Rename" };
        rename.Click += (_, _) => { noteRenaming = true; noteRenameText = NoteImport.Get(id)?.Title ?? ""; Render(); };
        menu.Items.Add(rename);
        if (voice)
        {
            // Only this note changes; the default for every note is in Settings › Notes.
            var silence = new MenuItem { Header = "Skip silence (this note)", ToggleType = MenuItemToggleType.CheckBox, IsChecked = NoteSkipSilence(id) };
            silence.Click += (_, _) => NoteSetForThis(id, "skipSilence", !NoteSkipSilence(id), S.NoteSkipSilence);
            var ums = new MenuItem { Header = "Skip ums (this note)", ToggleType = MenuItemToggleType.CheckBox, IsChecked = NoteSkipUms(id) };
            ums.Click += (_, _) => NoteSetForThis(id, "skipUms", !NoteSkipUms(id), S.NoteSkipUms);
            menu.Items.Add(silence);
            menu.Items.Add(ums);
            NoteSpeedItems(menu);
        }
        var tagsItem = new MenuItem { Header = "Tags…" };
        tagsItem.Click += (_, _) => EditTags(id);
        menu.Items.Add(tagsItem);
        // Shared in to read or play back, it sits on Home; Move to Notes files it, and any note can go back.
        {
            var move = new MenuItem { Header = note.Home ? "Move to Notes" : "Move to Home" };
            move.Click += (_, _) =>
            {
                if (note.Home) { MoveToNotes(id); return; } // also turns Notes on, so it has somewhere to show
                try { Notes.SetHome(id, true); } catch { Toast("Couldn't move it"); return; }
                Toast("Moved to Home");
                Render();
            };
            menu.Items.Add(move);
        }
        var copy = new MenuItem { Header = "Copy text" };
        copy.Click += (_, _) => { _ = TextInjector.Copy(note.Text); Toast("Copied"); };
        menu.Items.Add(copy);
        var delete = new MenuItem { Header = "Delete note" };
        delete.Click += (_, _) => DeleteNote(id);
        menu.Items.Add(delete);
        more.ContextMenu = menu;
        col.Children.Add(Spread(back, more));

        // The title (Rename edits it here; saving it empty removes it and stops the AI making another).
        if (noteRenaming)
        {
            var (box, input) = Ui.Field(noteRenameText, "Title");
            void Save() { NoteImport.SetTitle(id, noteRenameText); noteRenaming = false; Render(); }
            input.TextChanged += (_, _) => noteRenameText = input.Text ?? "";
            input.KeyDown += (_, e) => { if (e.Key == Key.Enter) { e.Handled = true; Save(); } };
            input.AttachedToVisualTree += (_, _) => Dispatcher.UIThread.Post(() => { input.Focus(); input.SelectAll(); });
            col.Children.Add(Spaced(Spread(box, Ui.Button("Cancel", () => { noteRenaming = false; Render(); }), Ui.Button("Save", Save, filled: true)), 0, 14, 0, 0));
        }
        else if (info?.Title is { } title) col.Children.Add(Spaced(Ui.Heading(title, 30), 4, 14, 0, 0));

        var stamp = DateTimeOffset.FromUnixTimeMilliseconds(note.Time).LocalDateTime.ToString("dddd, MMM d · h:mm tt", CultureInfo.InvariantCulture);
        if (info?.Source != null) stamp += " · from " + info.Source;
        col.Children.Add(Spaced(Ui.Text(stamp, 13.5, C.Sub), 4, noteRenaming || info?.Title != null ? 6 : 16, 0, 10));
        // Its tags: click one for every note with it, "+ Tag" to add or remove some.
        var tagRow = new WrapPanel { Margin = new Thickness(0, 0, 0, 8) };
        foreach (var t in note.Tags ?? new()) tagRow.Children.Add(TagChip(t, () => ShowTag(t)));
        tagRow.Children.Add(TagChip("+ Tag", () => EditTags(id), quiet: true));
        col.Children.Add(tagRow);

        // Summary and Timeline: small buttons above the text, each opening right under them. They're reached for
        // instead of reading, so they come first and the text follows.
        var segments = info?.Segments ?? new();
        var buttons = Ui.Row(NotePill("notes", "Summary", noteSummaryShown, () =>
        {
            noteSummaryShown = !noteSummaryShown;
            if (noteSummaryShown && NoteImport.Get(id)?.Summary(S.NoteSummaryLevel) == null) Summarize(note, S.NoteSummaryLevel, voice, false);
            else Render();
        }));
        if (voice && segments.Count >= 2)
        {
            var timeline = NotePill("schedule", "Timeline", noteTimelineShown, () =>
            {
                noteTimelineShown = !noteTimelineShown;
                if (noteTimelineShown && NoteImport.Get(id)?.Index == null) RunNote(id, "Making the timeline…", () => NoteImport.MakeIndex(S, id, segments));
                else Render();
            });
            timeline.Margin = new Thickness(8, 0, 0, 0);
            buttons.Children.Add(timeline);
        }
        // The whole text in one click (a summary has its own copy button on its panel).
        var copyPill = NotePill("copy", "Copy text", false, () => { _ = TextInjector.Copy(note.Text); Toast("Copied"); });
        copyPill.Margin = new Thickness(8, 0, 0, 0);
        buttons.Children.Add(copyPill);
        col.Children.Add(Spaced(buttons, 0, 0, 0, 14));

        noteBusy.TryGetValue(id, out var busy);
        noteMarks.Clear();
        noteMarkLit = -1;
        if (noteError.TryGetValue(id, out var err)) col.Children.Add(Spaced(Ui.Text("Couldn't do that: " + err, 14, C.Warn), 4, 0, 0, 12));
        if (noteSummaryShown) col.Children.Add(Spaced(SummaryPanel(note, info, voice, busy), 0, 0, 0, 14));
        if (noteTimelineShown && voice) col.Children.Add(Spaced(TimelinePanel(id, info, segments, busy), 0, 0, 0, 14));

        // The text. A voice note's is built word by word so a click plays from that word and playback lights it up.
        Control body;
        // Opened from a search: the words searched for are marked, and Play starts at the first of them.
        var findWords = NoteFind.Words(noteFind);
        int? firstHit = null;
        noteRuns.Clear();
        noteLit = -1;
        noteText = null;
        noteHint = null;
        if (voice)
        {
            // Shown until the first click on a word or its ✕; this computer only.
            void HintSeen()
            {
                if (noteHint != null) noteHint.IsVisible = false;
                if (S.NoteWordHintSeen) return;
                S.NoteWordHintSeen = true;
                S.Save();
            }
            if (!S.NoteWordHintSeen)
            {
                var hint = Spaced(Spread(Ui.Text("Click any word to play from there", 13.5, C.Sub), CloseButton(HintSeen)), 4, 0, 0, 8);
                noteHint = hint;
                col.Children.Add(hint);
            }
            var t = noteText = new TextBlock { FontSize = 16.5, FontFamily = C.Sans, Foreground = C.Text, TextWrapping = TextWrapping.Wrap, LineHeight = 16.5 * 1.5, Cursor = Cursors.Hand, Background = Brushes.Transparent };
            // Screen readers get the whole text as one block; the words aren't stops for Tab.
            Avalonia.Automation.AutomationProperties.SetName(t, note.Text);
            KeyboardNavigation.SetIsTabStop(t, false);
            var inlines = new Avalonia.Controls.Documents.InlineCollection();
            noteStarts = new int[noteWords.Count];
            var pos = 0;
            for (var i = 0; i < noteWords.Count; i++)
            {
                if (i > 0)
                {
                    var gap = noteWords[i].Start - noteWords[i - 1].End >= 2.0 ? "\n\n" : " ";
                    inlines.Add(new Avalonia.Controls.Documents.Run(gap));
                    pos += gap.Length;
                }
                var run = new Avalonia.Controls.Documents.Run(noteWords[i].Text);
                if (findWords.Count > 0 && findWords.Any(w => noteWords[i].Text.Contains(w, StringComparison.OrdinalIgnoreCase)))
                {
                    run.Background = HitBrush;
                    run.FontWeight = FontWeight.SemiBold;
                    firstHit ??= i;
                }
                inlines.Add(run);
                noteRuns.Add(run);
                noteStarts[i] = pos;
                pos += noteWords[i].Text.Length;
            }
            t.Inlines = inlines;
            // Runs don't take clicks here, so the click is matched to the word under it.
            t.PointerReleased += (_, e) =>
            {
                if (e.InitialPressMouseButton != MouseButton.Left) return;
                var hit = t.TextLayout.HitTestPoint(e.GetPosition(t));
                if (!hit.IsInside) return;
                var i = Array.BinarySearch(noteStarts, hit.TextPosition);
                if (i < 0) i = ~i - 1;
                if (i >= 0 && i < noteWords.Count && hit.TextPosition < noteStarts[i] + noteWords[i].Text.Length) { HintSeen(); NotePlay(noteWords[i].Start); }
            };
            body = t;
        }
        else
        {
            var t = Selectable(note.Text, 16.5);
            if (findWords.Count > 0) Marked(t, note.Text, findWords);
            body = t;
        }
        col.Children.Add(Ui.Card(body, 24));

        if (voice && firstHit is { } jump && NotePlayer.File != noteFile && noteResumeAt == 0)
        {
            noteResumeAt = noteWords[jump].Start;
            var at = noteStarts[jump];
            var text = noteText!;
            Dispatcher.UIThread.Post(() =>
            {
                // Scrolled so the first match sits about a third of the way down.
                var word = text.TextLayout.HitTestTextPosition(at);
                if (text.TranslatePoint(word.TopLeft, scroller) is not { } p) return;
                var view = scroller.Viewport.Height;
                scroller.Offset = new Vector(scroller.Offset.X, Math.Clamp(scroller.Offset.Y + p.Y - view / 3, 0, Math.Max(0, scroller.Extent.Height - view)));
            }, DispatcherPriority.Loaded);
        }

        if (voice) { playerHost.Child = NotePlayerBar(); playerHost.IsVisible = true; }
    }

    private void Summarize(Note n, int level, bool voice, bool redo)
    {
        if (!redo && NoteImport.Get(n.Id)?.Summary(level) != null) { Render(); return; }
        RunNote(n.Id, "Summarizing…", () => NoteImport.Summarize(S, n.Id, n.Text, level, voice));
    }

    private Control SummaryPanel(Note n, NoteImport.Info? info, bool voice, string? busy)
    {
        var level = S.NoteSummaryLevel;
        // The length, e.g. "Short ▾", in the header: it picks another and shows (or makes) that summary.
        var lengths = Ui.Menu();
        for (var l = 1; l <= NoteMedia.LevelNames.Length; l++)
        {
            var lv = l;
            var item = new MenuItem { Header = NoteMedia.LevelNames[l - 1], ToggleType = MenuItemToggleType.CheckBox, IsChecked = level == l };
            item.Click += (_, _) =>
            {
                S.NoteSummaryLevel = lv;
                S.Save();
                Summarize(n, lv, voice, false);
            };
            lengths.Items.Add(item);
        }
        var length = Ui.Text(NoteMedia.LevelNames[level - 1] + " ▾", 13, C.Sub);
        length.Cursor = Cursors.Hand;
        length.Background = Brushes.Transparent;
        length.ContextMenu = lengths;
        void Pick() => lengths.Open(length);
        length.OnClick(Pick, handled: true);
        var box = Ui.Stack(Spaced(Spread(Ui.Text("Summary", 15.5, bold: true), Ui.Keys(length, Pick, "Summary length: " + NoteMedia.LevelNames[level - 1])), 0, 0, 0, 10));
        if (busy == "Summarizing…") box.Children.Add(Skeleton());
        else if (info?.Summary(level) is { } summary)
        {
            box.Children.Add(Selectable(summary, 15.5));
            var copy = Ui.Button("Copy", () => { _ = TextInjector.Copy(summary); Toast("Copied"); }, icon: "copy");
            copy.Margin = new Thickness(0, 10, 8, 0);
            var redo = Ui.Button("Redo", () => Summarize(n, level, voice, true));
            redo.Margin = new Thickness(0, 10, 0, 0);
            box.Children.Add(Ui.Row(copy, redo));
        }
        else box.Children.Add(Ui.Button("Summarize", () => Summarize(n, level, voice, false), filled: true));
        return Ui.Card(box, 22);
    }

    /** The timeline as plain text: topic headings, then "m:ss  point" lines. */
    private static string TimelineText(List<NoteMedia.Point> points)
    {
        var b = new System.Text.StringBuilder();
        var heading = "";
        foreach (var p in points)
        {
            if (p.Topic.Length > 0 && !p.Topic.Equals(heading, StringComparison.OrdinalIgnoreCase))
            {
                heading = p.Topic;
                if (b.Length > 0) b.Append('\n');
                b.Append(p.Topic).Append('\n');
            }
            b.Append(NoteMedia.Clock(p.Time)).Append("  ").Append(p.Text).Append('\n');
        }
        return b.ToString().TrimEnd();
    }

    private Control TimelinePanel(long id, NoteImport.Info? info, List<NoteMedia.Segment> segments, string? busy)
    {
        var box = Ui.Stack(Ui.Text("Timeline", 15.5, bold: true),
            Spaced(Ui.Text("Every point in the order it was said. Click one to hear it.", 13, C.Sub), 0, 2, 0, 8));
        var points = info?.Index;
        if (busy == "Making the timeline…") box.Children.Add(Skeleton());
        else if (points == null)
            box.Children.Add(Ui.Button("Make the timeline", () => RunNote(id, "Making the timeline…", () => NoteImport.MakeIndex(S, id, segments)), filled: true));
        else if (points.Count == 0) box.Children.Add(Ui.Text("Nothing to put on it.", 14, C.Sub));
        else
        {
            var lastTopic = "";
            foreach (var p in points)
            {
                if (p.Topic.Length > 0 && !p.Topic.Equals(lastTopic, StringComparison.OrdinalIgnoreCase))
                    box.Children.Add(Spaced(Ui.Text(p.Topic.ToUpperInvariant(), 11.5, C.Sub, bold: true), 0, 10, 0, 2));
                lastTopic = p.Topic;
                // An accent bar and bold text mark the point being played (see NoteShow).
                var bar = new Border { Width = 3, CornerRadius = new CornerRadius(1.5), Margin = new Thickness(0, 2, 8, 2), Background = Brushes.Transparent };
                DockPanel.SetDock(bar, Dock.Left);
                var time = Ui.Text(NoteMedia.Clock(p.Time), 14, C.Link);
                time.Width = 52;
                DockPanel.SetDock(time, Dock.Left);
                var text = Ui.Text(p.Text, 14.5);
                var row = new DockPanel { Margin = new Thickness(0, 3, 0, 3), Background = Brushes.Transparent, Cursor = Cursors.Hand };
                row.Children.Add(bar);
                row.Children.Add(time);
                row.Children.Add(text);
                noteMarks.Add((p.Time, bar, text));
                var at = p.Time;
                row.OnClick(() => NotePlay(at));
                box.Children.Add(Ui.Keys(row, () => NotePlay(at), NoteMedia.Clock(p.Time) + ", " + p.Text));
            }
            var redo = Ui.Button("Redo", () => RunNote(id, "Making the timeline…", () => NoteImport.MakeIndex(S, id, segments)));
            var copy = Ui.Button("Copy", () => { _ = TextInjector.Copy(TimelineText(points)); Toast("Copied"); }, icon: "copy");
            box.Children.Add(Spaced(Ui.Row(copy, redo), 0, 10, 0, 0));
        }
        return Ui.Card(box, 22);
    }

    // ---------- the player ----------

    /** What playback jumps over: stretches with no voice and "um"s, as switched on in the ⋮ menu. */
    private void NoteRecut() =>
        noteCuts = NoteMedia.Merge((openNoteId is { } on && NoteSkipSilence(on) ? noteSilence ?? new List<NoteMedia.Cut>() : new List<NoteMedia.Cut>())
            .Concat(openNoteId is { } ou && NoteSkipUms(ou) ? NoteMedia.FillerCuts(noteWords) : new List<NoteMedia.Cut>()));

    /** A note's Skip silence / Skip ums: its own choice from the ⋮ menu, else the default in Settings › Notes. */
    private bool NoteSkipSilence(long id) => NoteImport.Get(id)?.SkipSilence ?? S.NoteSkipSilence;
    private bool NoteSkipUms(long id) => NoteImport.Get(id)?.SkipUms ?? S.NoteSkipUms;

    /** The ⋮ menu changes only this note; picking the same as the default goes back to following it. */
    private void NoteSetForThis(long id, string key, bool on, bool def)
    {
        NoteImport.Update(id, o => { if (on == def) o.Remove(key); else o[key] = on; });
        NoteRecut();
    }

    /** The speed playing now: Auto's, or the one picked on the wheel. */
    private double NoteSpeedNow => S.NoteAutoSpeed ? noteAutoNow : S.NoteSpeed;
    private string NoteSpeedText => (S.NoteAutoSpeed ? "Auto " : "") + NoteMedia.SpeedLabel(NoteSpeedNow);
    private double noteAutoNow = 1;
    private DateTime noteAutoAt;
    private bool noteSpeedOpen;
    private TextBlock? noteSpeedLabel;

    /** Changing speed restarts ffplay or mpv here, so Auto changes it less often and only between words. */
    private static readonly bool SmoothSpeed = false;

    /**
     * Play, a position bar with the time gone and left under its ends, and the speed. The speed button opens the
     * speed wheel under the bar; scrolling over the button changes the speed too, and right-clicking it goes back to 1×.
     */
    private Control NotePlayerBar()
    {
        var playing = NotePlayer.Playing && NotePlayer.File == noteFile;
        var play = Ui.Button("", NoteToggle, filled: true, icon: playing ? "pause" : "play");
        var slider = noteSlider = new Slider
        {
            Theme = Ui.SeekBarTheme(Accent), Minimum = 0, Maximum = Math.Max(0.1, noteDuration),
            Value = NotePlayer.File == noteFile ? NotePlayer.Position : 0,
        };
        slider.ValueChanged += (_, e) =>
        {
            if (noteSliderSetting) return;
            if (NotePlayer.File == noteFile) NotePlayer.Seek(e.NewValue);
            noteResumeAt = e.NewValue;
            NoteShow(e.NewValue);
        };
        noteElapsed = Ui.Text("", 12, C.Sub);
        noteLeft = Ui.Text("", 12, C.Sub);
        noteLeft.HorizontalAlignment = HorizontalAlignment.Right;
        var times = new Grid { Margin = new Thickness(0, -2, 0, 0) };
        times.Children.Add(noteElapsed);
        times.Children.Add(noteLeft);
        var middle = Ui.Stack(slider, times);
        middle.Margin = new Thickness(14, 0, 14, 0);
        middle.VerticalAlignment = VerticalAlignment.Center;
        var speed = Ui.Button(NoteSpeedText, () => { noteSpeedOpen = !noteSpeedOpen; playerHost.Child = NotePlayerBar(); });
        noteSpeedLabel = (speed.Child as Panel)?.Children.OfType<TextBlock>().FirstOrDefault();
        Avalonia.Automation.AutomationProperties.SetName(speed, "Playback speed");
        ToolTip.SetTip(speed, "Click for the speed wheel. Scroll to change it, right-click for 1×.");
        speed.PointerWheelChanged += (_, e) =>
        {
            e.Handled = true;
            NotePickSpeed(NoteMedia.NearestWheel(S.NoteSpeed) + (e.Delta.Y > 0 ? 0.1 : -0.1));
        };
        speed.PointerReleased += (_, e) =>
        {
            if (e.InitialPressMouseButton != MouseButton.Right) return;
            e.Handled = true;
            S.NoteAutoSpeed = false;
            NotePickSpeed(1);
        };
        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.Children.Add(play);
        Grid.SetColumn(middle, 1); g.Children.Add(middle);
        Grid.SetColumn(speed, 2); g.Children.Add(speed);
        var bar = Ui.Stack(g);
        if (noteSpeedOpen) bar.Children.Add(NoteSpeedDrawer());
        // Without ffplay or mpv the recording only plays from the start (pw-play, paplay or afplay).
        if (!noteCanSeek) bar.Children.Add(Spaced(Ui.Text("Install ffmpeg to jump to words, skip silence and change the speed.", 12.5, C.Sub), 0, 6, 0, 0));
        NoteShow(slider.Value);
        return new Border { Background = C.Card, BorderBrush = C.Line, BorderThickness = new Thickness(0, 1, 0, 0), Padding = new Thickness(24, 10, 24, 10), Child = bar };
    }

    /** Picking a speed yourself (wheel, scroll, right-click) turns Auto off. */
    private void NotePickSpeed(double v)
    {
        v = Math.Clamp(Math.Round(v * 10) / 10, NoteMedia.MinSpeed, NoteMedia.MaxSpeed);
        var autoWasOn = S.NoteAutoSpeed;
        S.NoteSpeed = v;
        S.NoteAutoSpeed = false;
        S.Save();
        NotePlayer.SetSpeed(v);
        if (autoWasOn || noteSpeedOpen) playerHost.Child = NotePlayerBar();
        else if (noteSpeedLabel != null) noteSpeedLabel.Text = NoteSpeedText;
    }

    /** Auto speed on or off, from the speed drawer or a note's ⋮ menu (the same setting as Settings › Notes). */
    private void NoteSetAuto(bool on)
    {
        S.NoteAutoSpeed = on;
        S.Save();
        noteAutoNow = Math.Max(1, S.NoteSpeed);
        noteAutoAt = default;
        if (!on) NotePlayer.SetSpeed(S.NoteSpeed);
        playerHost.Child = NotePlayerBar();
    }

    private void NoteSetTargetWpm(int w)
    {
        S.NoteTargetWpm = w;
        S.Save();
        noteAutoAt = default;
        playerHost.Child = NotePlayerBar();
    }

    /** A voice note's ⋮ menu: Auto speed and the pace it aims for, without opening the speed drawer. */
    private void NoteSpeedItems(ContextMenu menu)
    {
        var auto = new MenuItem { Header = "Auto speed", ToggleType = MenuItemToggleType.CheckBox };
        auto.Click += (_, _) => NoteSetAuto(!S.NoteAutoSpeed);
        var aim = new MenuItem { Header = "Auto speed aims for" };
        var paces = NoteMedia.TargetWpm.Select(w =>
        {
            var item = new MenuItem { Header = $"{w} words a minute", ToggleType = MenuItemToggleType.CheckBox };
            item.Click += (_, _) => NoteSetTargetWpm(w);
            aim.Items.Add(item);
            return (w, item);
        }).ToList();
        // The speed drawer can change these while the page stays open, so they're read again each time it opens.
        void Fresh()
        {
            auto.IsChecked = S.NoteAutoSpeed;
            aim.IsEnabled = S.NoteAutoSpeed;
            foreach (var (w, item) in paces) item.IsChecked = w == S.NoteTargetWpm;
        }
        Fresh();
        menu.Opened += (_, _) => Fresh();
        menu.Items.Add(auto);
        menu.Items.Add(aim);
    }

    /** Under the bar: the speed wheel, Auto speed, and the pace Auto aims for. */
    private Control NoteSpeedDrawer()
    {
        var wheel = SpeedWheel(S.NoteSpeed, NotePickSpeed);
        var auto = Ui.SettingRow("Auto speed", "Speeds up where the talking is slow, never below 1×", Ui.Switch(S.NoteAutoSpeed, NoteSetAuto));
        auto.Margin = new Thickness(0, 0, 0, 4);
        var side = Ui.Stack(auto);
        if (S.NoteAutoSpeed)
            side.Children.Add(MenuButton($"Aim for {S.NoteTargetWpm} words a minute", NoteMedia.TargetWpm.Select(w => $"{w} words a minute").ToArray(),
                Array.IndexOf(NoteMedia.TargetWpm, S.NoteTargetWpm), i => NoteSetTargetWpm(NoteMedia.TargetWpm[i])));
        else side.Children.Add(Ui.Text("Scroll or drag the wheel to pick a speed, 0.5× to 4×.", 13, C.Sub));
        side.Margin = new Thickness(20, 0, 0, 0);
        side.VerticalAlignment = VerticalAlignment.Center;
        var g = new Grid { Margin = new Thickness(0, 8, 0, 4) };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.Children.Add(wheel);
        Grid.SetColumn(side, 1); g.Children.Add(side);
        return g;
    }

    /**
     * A scroll wheel of speeds, faster at the top: the mouse wheel, a drag, the arrow keys or a click on a speed
     * above or below moves it one 0.1× step at a time.
     */
    private static Border SpeedWheel(double value, Action<double> picked)
    {
        var speeds = NoteMedia.WheelSpeeds;
        var i = Array.IndexOf(speeds, NoteMedia.NearestWheel(value));
        const double rowH = 24;
        var rows = new StackPanel();
        var box = new Border
        {
            Background = C.Bg, BorderBrush = C.Line, BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(10),
            Padding = new Thickness(4), Width = 92, Child = rows, Focusable = true, Cursor = new Cursor(StandardCursorType.SizeNorthSouth),
        };
        void Paint()
        {
            rows.Children.Clear();
            for (var k = 2; k >= -2; k--)
            {
                var j = i + k;
                var t = new TextBlock
                {
                    Text = j >= 0 && j < speeds.Length ? NoteMedia.SpeedLabel(speeds[j]) : "", Height = rowH,
                    FontSize = k == 0 ? 17 : 13, FontWeight = k == 0 ? FontWeight.SemiBold : FontWeight.Normal,
                    Foreground = k == 0 ? C.Text : C.Sub, Opacity = k == 0 ? 1 : Math.Abs(k) == 1 ? 0.85 : 0.5,
                    HorizontalAlignment = HorizontalAlignment.Center, FontFamily = C.Sans, TextAlignment = TextAlignment.Center,
                };
                rows.Children.Add(k == 0 ? new Border { Background = C.Pill, CornerRadius = new CornerRadius(6), Child = t } : t);
            }
            Avalonia.Automation.AutomationProperties.SetName(box, "Speed " + NoteMedia.SpeedLabel(speeds[i]));
        }
        void Move(int d)
        {
            var n = Math.Clamp(i + d, 0, speeds.Length - 1);
            if (n == i) return;
            i = n;
            Paint();
            picked(speeds[i]);
        }
        Paint();
        box.PointerWheelChanged += (_, e) => { e.Handled = true; Move(e.Delta.Y > 0 ? 1 : -1); };
        box.KeyDown += (_, e) =>
        {
            if (e.Key == Key.Up) { e.Handled = true; Move(1); }
            else if (e.Key == Key.Down) { e.Handled = true; Move(-1); }
        };
        double? downY = null;
        var dragged = false;
        box.PointerPressed += (_, e) =>
        {
            if (!e.GetCurrentPoint(box).Properties.IsLeftButtonPressed) return;
            downY = e.GetPosition(box).Y; dragged = false; e.Pointer.Capture(box); box.Focus(); e.Handled = true;
        };
        box.PointerMoved += (_, e) =>
        {
            if (downY is not { } y0) return;
            var steps = (int)((y0 - e.GetPosition(box).Y) / rowH);
            if (steps == 0) return;
            dragged = true;
            Move(steps);
            downY = y0 - steps * rowH;
        };
        box.PointerReleased += (_, e) =>
        {
            e.Pointer.Capture(null);
            if (!dragged && downY is { } y) Move(2 - (int)Math.Clamp((y - 4) / rowH, 0, 4)); // a click on a speed above or below
            downY = null;
            e.Handled = true;
        };
        return box;
    }

    /** Auto speed while playing: step toward the speed that suits the talking at [at]. */
    private void NoteAutoStep(double at)
    {
        if (!S.NoteAutoSpeed) return;
        var now = DateTime.Now;
        if ((now - noteAutoAt).TotalSeconds < (SmoothSpeed ? 0.5 : 2.5)) return;
        var dt = noteAutoAt == default ? 1 : (now - noteAutoAt).TotalSeconds;
        var want = NoteMedia.AutoSpeed(NoteMedia.PaceAt(noteWords, at, quiet: noteSilence), S.NoteTargetWpm);
        var next = NoteMedia.Glide(noteAutoNow, want, dt);
        if (Math.Abs(next - noteAutoNow) < (SmoothSpeed ? 0.01 : 0.1)) { noteAutoAt = now; return; }
        // Changing speed restarts the sound here, so it waits for a gap between words.
        if (!SmoothSpeed && NoteMedia.WordAt(noteWords, at) >= 0) return;
        noteAutoAt = now;
        noteAutoNow = next;
        NotePlayer.SetSpeed(next);
        if (noteSpeedLabel != null) noteSpeedLabel.Text = NoteSpeedText;
    }

    /** Where Play starts when nothing is loaded yet: the start, or wherever the bar was dragged. */
    private double noteResumeAt;

    private void NoteToggle()
    {
        if (noteFile == null) return;
        if (NotePlayer.Playing && NotePlayer.File == noteFile) NotePlayer.Pause();
        else NotePlay(NotePlayer.File == noteFile ? NotePlayer.Position : noteResumeAt);
    }

    private void NotePlay(double from)
    {
        if (noteFile == null) return;
        noteFollow = true;
        noteScrollTo = null;
        if (S.NoteAutoSpeed && !NotePlayer.Playing) { noteAutoNow = Math.Max(1, noteAutoNow); noteAutoAt = default; }
        NotePlayer.Play(noteFile, from, NoteSpeedNow);
    }

    private void NotePlayerChanged() => Dispatcher.UIThread.Post(() =>
    {
        if (NotePlayer.Error is { } err) Toast("Couldn't play the recording: " + err);
        if (NotePlayer.File == null) noteResumeAt = 0;
        if (NotePlayer.Playing) noteTimer.Start(); else noteTimer.Stop();
        if (openNoteId != null && noteFile != null && playerHost.IsVisible) playerHost.Child = NotePlayerBar();
        NoteChip();
    });

    /** About 20 times a second while playing: jumps over a cut, moves the bar, lights up the word and follows it. */
    private void NoteTick()
    {
        if (!NotePlayer.Playing || NotePlayer.File != noteFile) { noteTimer.Stop(); return; }
        var at = NotePlayer.Position;
        if (noteCanSeek && NoteMedia.SkipTo(noteCuts, at) is { } to)
        {
            if (to >= noteDuration - 0.05) { NotePlayer.Pause(); NotePlayer.Seek(0); NoteShow(0); return; }
            NotePlayer.Seek(to);
            at = to;
        }
        NoteShow(at);
        if (noteCanSeek) NoteAutoStep(at);
        // Glides a third of the way to where the page should be on each tick.
        if (noteScrollTo is { } y)
        {
            var now = scroller.Offset.Y;
            var next = now + (y - now) * 0.3;
            if (Math.Abs(y - next) < 1) { next = y; noteScrollTo = null; }
            scroller.Offset = new Vector(scroller.Offset.X, next);
        }
    }

    private void NoteShow(double at)
    {
        if (noteSlider != null) { noteSliderSetting = true; noteSlider.Value = at; noteSliderSetting = false; }
        if (noteElapsed != null) noteElapsed.Text = NoteMedia.Clock(at);
        if (noteLeft != null) noteLeft.Text = "-" + NoteMedia.Clock(Math.Max(0, noteDuration - at));
        var here = NotePlayer.File == noteFile;
        // The timeline's point being played: the latest one at or before here.
        var m = -1;
        if (here)
            for (var k = 0; k < noteMarks.Count; k++)
                if (noteMarks[k].Time <= at && (m < 0 || noteMarks[k].Time >= noteMarks[m].Time)) m = k;
        if (m != noteMarkLit)
        {
            if (noteMarkLit >= 0 && noteMarkLit < noteMarks.Count) { noteMarks[noteMarkLit].Bar.Background = Brushes.Transparent; noteMarks[noteMarkLit].Text.FontWeight = FontWeight.Normal; }
            noteMarkLit = m;
            if (m >= 0) { noteMarks[m].Bar.Background = Accent; noteMarks[m].Text.FontWeight = FontWeight.SemiBold; }
        }
        var i = here ? NoteMedia.WordAt(noteWords, at + 0.02) : -1;
        if (i == noteLit) return;
        if (noteLit >= 0 && noteLit < noteRuns.Count) noteRuns[noteLit].Background = noteRuns[noteLit].FontWeight == FontWeight.SemiBold ? HitBrush : null; // searched-for words stay marked
        noteLit = i;
        if (i >= 0 && i < noteRuns.Count) noteRuns[i].Background = new SolidColorBrush(Color.FromArgb(0x55, 0x6E, 0xA8, 0xFE));
        NoteFollow(i, false);
    }

    /**
     * Keeps the word being played in view: once it leaves the comfortable middle of the page, the page glides so
     * it sits about a third of the way down ([force]: whatever it is now).
     */
    private void NoteFollow(int i, bool force)
    {
        if (!noteFollow || noteText == null || i < 0 || i >= noteStarts.Length || !NotePlayer.Playing) return;
        var word = noteText.TextLayout.HitTestTextPosition(noteStarts[i]);
        if (noteText.TranslatePoint(word.TopLeft, scroller) is not { } p) return;
        var view = scroller.Viewport.Height;
        if (view <= 0 || (!force && p.Y >= view * 0.1 && p.Y + word.Height <= view * 0.75)) return;
        noteScrollTo = Math.Clamp(scroller.Offset.Y + p.Y - view / 3, 0, Math.Max(0, scroller.Extent.Height - view));
    }

    private void NoteScrolledByHand()
    {
        if (openNoteId == null || noteFile == null || !noteFollow) return;
        noteFollow = false;
        noteScrollTo = null;
        NoteChip();
    }

    /** "Back to playing" shows while a voice note plays and the page was scrolled away from it. */
    private void NoteChip() =>
        followChip.IsVisible = openNoteId != null && noteFile != null && !noteFollow && NotePlayer.Playing && NotePlayer.File == noteFile;

    private void NoteFollowAgain()
    {
        noteFollow = true;
        NoteChip();
        NoteFollow(noteLit, true);
    }

    // ---------- Snippets ----------

    private void BuildSnippets(StackPanel col)
    {
        Intro(col, "Snippets", "Say a trigger phrase and it's replaced with the full text, exactly as you wrote it. The AI never rewrites snippet text.");
        if (editing == null && !editingNew)
            col.Children.Add(Spaced(Ui.Button("New snippet", () => { editingNew = true; Render(); }, filled: true), 0, 0, 0, 16));
        else col.Children.Add(Spaced(SnippetEditor(editing), 0, 0, 0, 16));
        col.Children.Add(new ColBreak());

        if (S.Snippets.Count == 0)
        {
            col.Children.Add(Ui.Card(Ui.Text("Example: say \"my email\" and get your full email address, or \"home address\" for your full street address.", 16, C.Sub), 22));
            return;
        }
        var rows = S.Snippets.Select(sn =>
        {
            var body = Ui.Text(sn.Text, 14.5, C.Sub);
            body.MaxLines = 3;
            body.TextTrimming = TextTrimming.CharacterEllipsis;
            var item = new Border
            {
                Padding = new Thickness(22, 15, 22, 15), Background = Brushes.Transparent, Cursor = Cursors.Hand,
                Child = Ui.Stack(Ui.Text($"“{sn.Trigger}”", 16, bold: true), body),
            };
            item.OnEnter(() => item.Background = C.Hover);
            item.OnLeave(() => item.Background = Brushes.Transparent);
            void Edit() { editing = sn; editingNew = false; Render(); scroller.Offset = default; }
            item.OnClick(Edit);
            return (Control)Ui.Keys(item, Edit, sn.Trigger);
        }).ToArray();
        col.Children.Add(Ui.List(rows));
    }

    private Control SnippetEditor(Snippet? existing)
    {
        var (tBox, trig) = Ui.Field(existing?.Trigger ?? "", "Trigger phrase you'll say");
        var (bBox, body) = Ui.Field(existing?.Text ?? "", "Text to insert", multiLine: true);
        void Close() { editing = null; editingNew = false; Render(); }
        var buttons = new List<Control>
        {
            Ui.Button("Save", () =>
            {
                var t = (trig.Text ?? "").Trim();
                var text = body.Text ?? "";
                if (t.Length == 0 || text.Trim().Length == 0) { Toast("Add a trigger and some text"); return; }
                S.Snippets.RemoveAll(x => x == existing || string.Equals(x.Trigger, t, StringComparison.OrdinalIgnoreCase));
                S.Snippets.Add(new Snippet(t, text));
                S.Save();
                Close();
            }, filled: true),
            Ui.Button("Cancel", Close),
        };
        if (existing != null) buttons.Add(Ui.Button("Delete", () => { S.Snippets.Remove(existing); S.Save(); Close(); }));
        var row = Ui.Row(buttons.ToArray());
        foreach (var b in row.Children) b.Margin = new Thickness(0, 0, 8, 0);
        var card = Ui.Card(Ui.Stack(
            Ui.Text(existing == null ? "New snippet" : "Edit snippet", 17, bold: true),
            Spaced(tBox, 0, 12, 0, 0), Spaced(bBox, 0, 10, 0, 14), row), 20);
        Dispatcher.UIThread.Post(() => trig.Focus());
        return card;
    }

    // ---------- Style ----------

    private void BuildStyle(StackPanel col)
    {
        Intro(col, "Style", "How the cleanup model writes what you say, per kind of app. Tokalot checks which app you're in when you press " + Host.Shortcut + "."
            + (Sh.IsWayland ? " On Wayland the desktop doesn't tell apps which window is in front, so every dictation uses “Everything else”." : ""));
        if (!S.CleanupReady)
        {
            var warn = Ui.Card(Ui.Text("AI cleanup isn't active, so styles won't apply yet. Pick a cleanup model and add its key in Settings.", 15, C.Warn), 18);
            warn.Cursor = Cursors.Hand;
            warn.OnClick(() => Go(Page.Settings));
            col.Children.Add(Spaced(warn, 0, 0, 0, 16));
        }

        col.Children.Add(Spaced(Ui.List(Ui.SettingRow("Polish my wording",
            "Off: your own words are kept, with fillers removed and punctuation and formatting fixed. On: the AI may also tighten and clarify what you said, " +
            $"and for a few seconds after each dictation {Host.Shortcut}+Z puts your own words back.",
            Ui.Switch(S.Polish, v => { S.Polish = v; S.Save(); }))), 0, 0, 0, 18));

        var tabs = new WrapPanel();
        foreach (var c in Catalog.Categories)
        {
            var on = c.Id == styleTab;
            var t = Ui.Stadium(new Border
            {
                Padding = new Thickness(16, 9, 16, 9), Margin = new Thickness(0, 0, 8, 8),
                Background = on ? C.Text : C.Card, BorderBrush = on ? C.Text : C.Pill, BorderThickness = new Thickness(1), Cursor = Cursors.Hand,
                Child = Ui.Text(c.Label, 14.5, on ? C.Card : C.Text),
            });
            var id = c.Id;
            t.OnClick(() => { styleTab = id; Render(); });
            tabs.Children.Add(Ui.Keys(t, () => { styleTab = id; Render(); }, c.Label));
        }
        col.Children.Add(Spaced(tabs, 0, 0, 0, 4));
        var cat = Catalog.CategoryById(styleTab);
        col.Children.Add(Spaced(Ui.Text(cat.Blurb, 14, C.Sub), 4, 0, 0, 12));

        var current = S.StyleFor(cat);
        col.Children.Add(Ui.List(Catalog.Styles.Select(st => (Control)Ui.Choice(st.Label, st.Example, current.Id == st.Id, () =>
        {
            S.CategoryStyles[cat.Id] = st.Id;
            S.Save();
            Render();
        })).ToArray()));
        if (cat.Id == "AI_CODE")
            col.Children.Add(Spaced(Ui.Text("In these apps Tokalot also keeps technical terms exact and puts file names, commands and code names in `backticks`. Lists use markdown dashes.", 13, C.Sub), 4, 8, 0, 0));
        if (cat.Id == "EMAIL")
            col.Children.Add(Spaced(Ui.Text("In email apps a spoken greeting and sign-off go on their own lines, with blank lines between paragraphs.", 13, C.Sub), 4, 8, 0, 0));

        // Apps you've dictated into (tap to change their category).
        var apps = History.All().Where(e => e.AppKey.Length > 0).GroupBy(e => e.AppKey).Select(g => g.First()).Take(30).ToList();
        if (apps.Count > 0)
        {
            col.Children.Add(new ColBreak());
            col.Children.Add(Spaced(Ui.Heading("Your apps", 28), 0, 28, 0, 4));
            col.Children.Add(Spaced(Ui.Text("Click an app to change which style it uses.", 14, C.Sub), 0, 0, 0, 12));
            var rows = apps.Select(e =>
            {
                var appCat = AppDetect.Categorize(new ActiveApp(e.AppKey, e.AppLabel), S);
                var row = new Border
                {
                    Padding = new Thickness(22, 13, 22, 13), Background = Brushes.Transparent, Cursor = Cursors.Hand,
                    Child = Spread(Ui.Text(e.AppLabel, 16), Ui.Text(appCat.Label, 14.5, C.Sub)),
                };
                row.OnEnter(() => row.Background = C.Hover);
                row.OnLeave(() => row.Background = Brushes.Transparent);
                var menu = Ui.Menu();
                foreach (var c in Catalog.Categories)
                {
                    var mi = new MenuItem { Header = c.Label, ToggleType = MenuItemToggleType.CheckBox, IsChecked = c.Id == appCat.Id };
                    var id = c.Id;
                    mi.Click += (_, _) => { S.AppOverrides[e.AppKey] = id; S.Save(); Render(); };
                    menu.Items.Add(mi);
                }
                row.ContextMenu = menu;
                row.OnClick(() => menu.Open(row));
                return (Control)Ui.Keys(row, () => menu.Open(row), e.AppLabel);
            }).ToArray();
            col.Children.Add(Ui.List(rows));
        }

        if (!col.Children.OfType<ColBreak>().Any()) col.Children.Add(new ColBreak());
        col.Children.Add(Spaced(Ui.Heading("Your instructions", 28), 0, 28, 0, 4));
        col.Children.Add(Spaced(Ui.Text("Applies everywhere. E.g. \"Use US spelling\", \"Write numbers as digits\", \"Never use exclamation points\".", 14, C.Sub), 0, 0, 0, 12));
        var (box, input) = Ui.Field(S.CustomInstructions, "Optional", multiLine: true);
        SaveWhenIdle(input, v => { S.CustomInstructions = v; S.Save(); });
        col.Children.Add(box);

        // Rarely used, so folded away at the bottom (same as Android).
        var adv = new StackPanel();
        var arrow = Ui.Text(styleAdvancedOpen ? "▴" : "▾", 15, C.Sub);
        var head = new Border { Background = Brushes.Transparent, Cursor = Cursors.Hand, Child = Ui.SettingRow("Advanced", "Terminal commands (beta)", arrow) };
        void Flip() { styleAdvancedOpen = !styleAdvancedOpen; Render(); }
        head.OnClick(Flip);
        col.Children.Add(Spaced(Ui.List(Ui.Keys(head, Flip, "Advanced")), 0, 28, 0, 0));
        if (styleAdvancedOpen)
        {
            adv.Children.Add(Spaced(Ui.List(Ui.SettingRow("Terminal commands (beta)",
                "In a terminal, what you say becomes a shell command: say what you want (\"show the ten biggest files here\") or speak a command (\"git commit dash m quote fix quote\"). " +
                "It is only pasted, never run, so you read it and press Enter yourself. Needs AI cleanup.",
                Ui.Switch(S.ShellCommands, v => { S.ShellCommands = v; S.Save(); }))), 0, 10, 0, 0));

            adv.Children.Add(Spaced(Ui.List(Ui.SettingRow("Start commands with \"shell\"",
                "On: in a terminal only a dictation that starts with \"shell\" becomes a command (\"shell, show me the ten biggest files\"); anything else is dictated normally, so prompts for Claude Code or another AI tool stay as you said them. " +
                "Off: everything you say in a terminal becomes a command.",
                Ui.Switch(S.ShellCue, v => { S.ShellCue = v; S.Save(); }))), 0, 10, 0, 0));

            col.Children.Add(adv);
        }
    }

    // ---------- Settings ----------

    private const string SetupPage = "Setup", PrivacyPage = "Privacy", SpeechPage = "Speech & AI", KeysPage = "API keys",
        NotesPage = "Notes", StoragePage = "Storage & stats", ImportsPage = "Imports";

    /** Pages that were folded into another; opening one opens where its settings are now. */
    private static readonly Dictionary<string, string> MovedPages = new() { [KeysPage] = SpeechPage, ["Recordings & usage"] = StoragePage };

    /** What's typed in the Settings search box, and a setting picked from its results to scroll to and flash. */
    private string settingsQuery = "";
    private string? settingsFind;

    /** Settings pages, in order, each with its sections in the order shown on it. Same pages as the Windows app. */
    private static readonly (string Name, string[] Sections)[] Pages =
    {
        (SetupPage, new[] { "Setup" }),
        (PrivacyPage, new[] { "Privacy" }),
        (SpeechPage, new[] { "Speech to text", "Voice notes and WhatsApp chats", "Offline model", "AI cleanup", "Speed and bad signal", "API keys" }),
        (NotesPage, new[] { "Notes" }),
        (ImportsPage, new[] { "Imports" }),
        ("Recording", new[] { "Recording", "Microphone", "Recording indicator" }),
        ("Appearance", new[] { "Appearance" }),
        ("Sync & backup", new[] { "Sync", "Backup" }),
        (StoragePage, new[] { "Recordings", "Usage" }),
        ("AI assistants", new[] { "AI assistants" }),
        ("About", new[] { "About" }),
    };

    /** The list of pages grouped by job, as on the phone (Keyboard is phone only). A page missing here still shows, at the end. */
    private static readonly (string? Group, string[] Pages)[] PageGroups =
    {
        (null, new[] { SetupPage }),
        ("Dictation", new[] { SpeechPage, "Recording", "AI assistants" }),
        ("Notes", new[] { NotesPage, ImportsPage }),
        ("App", new[] { PrivacyPage, "Appearance", "Sync & backup", StoragePage, "About" }),
    };

    /** Screenshot mode shows every Settings page one after another, so the pictures cover everything. */
    private static readonly bool ShotMode = Environment.GetCommandLineArgs().Skip(1).FirstOrDefault() == "--screenshots";

    /** The Settings page showing on the right. Null until Settings is first opened: then Setup while it isn't finished, else Privacy. */
    private string? settingsPage;
    private bool compactSettingsDetails;

    /** A section's small heading. Its tag carries the title, so BuildPages can tell where each section starts. */
    private static void Section(StackPanel col, string title)
    {
        var l = Ui.Label(title);
        l.Tag = "section:" + title;
        col.Children.Add(l);
    }

    /** Opens Settings on one page, for links that send the user there to fix something. */
    internal void OpenSettingsAt(string page)
    {
        settingsPage = MovedPages.TryGetValue(page, out var moved) ? moved : page;
        compactSettingsDetails = true;
        scroller.Offset = default;
        Go(Page.Settings);
    }

    /**
     * Lays the finished Settings page out as pages: a list of them down the left, each with a line saying what
     * it's set to, and the open page's sections on the right. The sections are built as before; this only keeps
     * the open page's (each heading and everything up to the next heading). Anything before the first section
     * (the page title) stays on top.
     */
    private void BuildPages(StackPanel col)
    {
        var items = col.Children.ToList();
        col.Children.Clear(); // a control can only have one parent, so let go of them all before moving them
        var sections = new Dictionary<string, List<Control>>();
        List<Control>? current = null;
        foreach (var e in items)
        {
            if (e.Tag is string t && t.StartsWith("section:", StringComparison.Ordinal)) sections[t["section:".Length..]] = current = new List<Control>();
            if (current != null) current.Add(e); else col.Children.Add(e);
        }
        var shown = Pages.Where(p => p.Sections.Any(sections.ContainsKey)).ToList();
        if (shown.All(p => p.Name != settingsPage)) settingsPage = SetupComplete ? PrivacyPage : SetupPage;

        var body = new StackPanel();
        foreach (var (name, titles) in shown)
        {
            if (!ShotMode && name != settingsPage) continue;
            body.Children.Add(Spaced(Ui.Heading(name, 30), 0, body.Children.Count == 0 ? 0 : 36, 0, 0));
            var parts = titles.Where(sections.ContainsKey).ToList();
            foreach (var title in parts)
            {
                var part = sections[title];
                // A page holding one section of its own name doesn't need the small heading as well.
                var skipHeading = parts.Count == 1;
                for (int i = skipHeading ? 1 : 0; i < part.Count; i++)
                {
                    if (i == (skipHeading ? 1 : 0) && title == parts[0])
                        part[i].Margin = new Thickness(part[i].Margin.Left, 14, part[i].Margin.Right, part[i].Margin.Bottom);
                    body.Children.Add(part[i]);
                }
            }
        }

        var pageList = new StackPanel();
        var rows = SettingRows(shown, sections);
        void FillList()
        {
            pageList.Children.Clear();
            if (settingsQuery.Trim().Length == 0)
            {
                // Grouped by job under small headings, as on the phone. Setup stays on top on its own.
                foreach (var (group, names) in PageGroups)
                {
                    var here = shown.Where(s => names.Contains(s.Name)).ToList();
                    if (here.Count == 0) continue;
                    if (group != null) pageList.Children.Add(Spaced(Ui.Label(group), 14, 16, 0, 4));
                    foreach (var (name, _) in here) pageList.Children.Add(PageItem(name, name == settingsPage));
                }
                foreach (var (name, _) in shown.Where(s => !PageGroups.Any(g => g.Pages.Contains(s.Name))))
                    pageList.Children.Add(PageItem(name, name == settingsPage));
                return;
            }
            var hits = SettingsSearch.Find(settingsQuery, rows);
            if (hits.Count == 0)
            {
                var none = Ui.Text($"Nothing matches \"{settingsQuery.Trim()}\". Try another word, like dark, offline or speed.", 13.5, C.Sub);
                none.TextWrapping = TextWrapping.Wrap;
                none.Margin = new Thickness(14, 8, 8, 0);
                pageList.Children.Add(none);
            }
            foreach (var h in hits) pageList.Children.Add(SearchHit(h));
        }
        var (searchBox, search) = Ui.Field(settingsQuery, "Search settings");
        Avalonia.Automation.AutomationProperties.SetName(search, "Search settings");
        search.TextChanged += (_, _) => { settingsQuery = search.Text ?? ""; FillList(); };
        searchBox.Margin = new Thickness(0, 0, 0, 10);
        FillList();
        var list = Ui.Stack(searchBox, pageList);
        if (Compact)
        {
            if (!compactSettingsDetails && !ShotMode)
            {
                col.Children.Add(list);
                return;
            }
            col.Children.Add(Spaced(Ui.Button("‹ All settings", () =>
            {
                compactSettingsDetails = false;
                scroller.Offset = default;
                Render();
            }), 0, 0, 0, 14));
            col.Children.Add(body);
        }
        else
        {
            var grid = new Grid { Margin = new Thickness(0, 4, 0, 0) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(250) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(32) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.Children.Add(list);
            Grid.SetColumn(body, 2);
            grid.Children.Add(body);
            col.Children.Add(grid);
        }
        if (settingsFind is { } want)
        {
            settingsFind = null;
            Dispatcher.UIThread.Post(() =>
            {
                if (TextBlocks(body).FirstOrDefault(t => t.Text == want) is not { } hit) return;
                // The row: the nearest Grid or Border around the title (a SettingRow is a Grid, a LinkRow a Border).
                Control row = hit;
                while (row.Parent is Control p) { row = p; if (row is Grid or Border) break; }
                row.BringIntoView();
                var flash = new SolidColorBrush(Color.FromArgb(0x55, 0x6E, 0xA8, 0xFE));
                void Set(IBrush? b) { if (row is Panel panel) panel.Background = b; else if (row is Border bo) bo.Background = b; }
                Set(flash);
                DispatcherTimer.RunOnce(() => Set(null), TimeSpan.FromMilliseconds(1600));
            }, DispatcherPriority.Background);
        }
    }

    private static IEnumerable<TextBlock> TextBlocks(object? e)
    {
        switch (e)
        {
            case TextBlock t: yield return t; break;
            case Panel p: foreach (var c in p.Children) foreach (var t in TextBlocks(c)) yield return t; break;
            case Decorator d when d.Child != null: foreach (var t in TextBlocks(d.Child)) yield return t; break;
            case ContentControl cc when cc.Content != null: foreach (var t in TextBlocks(cc.Content)) yield return t; break;
        }
    }

    /** Every setting on every page, for the search box: the titles on its rows, with the line under each. */
    private static List<SettingsSearch.Row> SettingRows(List<(string Name, string[] Sections)> shown, Dictionary<string, List<Control>> sections)
    {
        var rows = new List<SettingsSearch.Row>();
        foreach (var (page, titles) in shown)
            foreach (var section in titles)
            {
                if (!sections.TryGetValue(section, out var part)) continue;
                foreach (var e in part.Skip(1))
                    foreach (var t in TextBlocks(e))
                    {
                        var title = (t.Text ?? "").Trim();
                        if (Math.Abs(t.FontSize - 15) > 0.6 || title.Length is 0 or > 60 || char.IsDigit(title[0]) || title == page) continue;
                        var sub = (t.Parent as Panel)?.Children.OfType<TextBlock>().FirstOrDefault(x => x != t)?.Text ?? "";
                        rows.Add(new SettingsSearch.Row(title, sub, page, titles.Length > 1 && section != page ? $"{page} › {section}" : page));
                    }
            }
        return rows.GroupBy(r => (r.Title, r.Page)).Select(g => g.First()).ToList();
    }

    /** A search result in the list on the left: the setting and where it is. Click it to go there. */
    private Control SearchHit(SettingsSearch.Hit h)
    {
        var where = Ui.Text(h.Where + (h.Note != null ? " · " + h.Note : ""), 12.5, C.Sub);
        where.TextWrapping = TextWrapping.Wrap;
        var texts = Ui.Stack(Ui.Text(h.Title, 15, C.Text), where);
        var b = new Border { Child = texts, CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 8, 14, 8), Margin = new Thickness(0, 0, 0, 4), Background = Brushes.Transparent, Cursor = Cursors.Hand };
        b.OnEnter(() => b.Background = C.Hover);
        b.OnLeave(() => b.Background = Brushes.Transparent);
        void Open() { settingsQuery = ""; settingsPage = h.Page; compactSettingsDetails = true; settingsFind = h.Title; scroller.Offset = default; Render(); }
        b.OnClick(Open);
        return Ui.Keys(b, Open, $"{h.Title}, {h.Where}");
    }

    /** A button showing the current choice; clicking it lists the choices, ticked one first. */
    private static Border MenuButton(string label, string[] items, int selected, Action<int> pick)
    {
        var menu = Ui.Menu();
        for (var i = 0; i < items.Length; i++)
        {
            var at = i;
            var item = new MenuItem { Header = items[i], ToggleType = MenuItemToggleType.CheckBox, IsChecked = i == selected };
            item.Click += (_, _) => pick(at);
            menu.Items.Add(item);
        }
        Border b = null!;
        b = Ui.Button(label + " ▾", () => menu.Open(b));
        b.ContextMenu = menu;
        return b;
    }

    /** One page in the list on the left: its name and what it's set to. Click it (or Enter) to open it. */
    private Control PageItem(string name, bool active)
    {
        var (sub, warn) = PageSummary(name);
        var texts = Ui.Stack(Ui.Text(name, 15.5, C.Text, bold: active));
        if (sub.Length > 0)
        {
            var line = Ui.Text(sub, 12.5, warn ? C.Warn : C.Sub);
            line.TextWrapping = TextWrapping.Wrap;
            texts.Children.Add(line);
        }
        var b = new Border
        {
            Child = texts, CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 9, 14, 9), Margin = new Thickness(0, 0, 0, 4),
            Background = active ? C.NavActive : Brushes.Transparent, Cursor = Cursors.Hand,
        };
        b.OnEnter(() => { if (!active) b.Background = C.Hover; });
        b.OnLeave(() => { if (!active) b.Background = Brushes.Transparent; });
        void OpenPage() { settingsPage = name; compactSettingsDetails = true; scroller.Offset = default; Render(); }
        if (Compact) b.MinHeight = 48;
        b.OnClick(OpenPage);
        return Ui.Keys(b, OpenPage, sub.Length > 0 ? $"{name}, {sub}" : name);
    }

    /** The microphones (Settings › Recording › Microphone), looked up at most every few seconds: on Linux it runs pactl. */
    private List<Mic>? micCache;
    private DateTime micCacheAt;

    private List<Mic> AllMics()
    {
        if (micCache == null || DateTime.UtcNow - micCacheAt > TimeSpan.FromSeconds(5))
        {
            try { micCache = Recorder.Mics(); } catch { micCache = new(); }
            micCacheAt = DateTime.UtcNow;
        }
        return micCache;
    }

    private string MicName(string id) => AllMics().FirstOrDefault(m => m.Id == id)?.Name ?? id;

    /** The line under a page's name in the list, and whether it needs attention. */
    private (string Text, bool Warn) PageSummary(string name)
    {
        static string OnOff(bool on) => on ? "on" : "off";
        return name switch
        {
            SetupPage => SetupComplete ? ("All set", false) : (ModelManager.Supported ? "Add a key or the offline model" : "Add a Groq key", true),
            PrivacyPage => (Privacy.Current(S) is { } l ? Privacy.Label(l) : "Custom", false),
            SpeechPage => Catalog.Services.Count(v => S.Key(v.Id).Length > 0) is var keys
                ? ($"{(S.Stt == "LOCAL" ? "On this computer" : S.SttOption.Label)} · cleanup {(S.Cleanup == "OFF" ? "off" : S.CleanupOption.Label)} · {(keys == 0 ? "no API keys yet" : keys == 1 ? "1 key" : $"{keys} keys")}",
                    keys == 0 && S.Stt != "LOCAL") : ("", false),
            ImportsPage => ImportsSummary(),
            NotesPage => (!S.NotesBeta ? "Off" : string.Join(" · ", new[] { S.NoteAutoSpeed ? "Auto speed" : NoteMedia.SpeedLabel(S.NoteSpeed),
                S.NoteSkipSilence ? "skip silence" : null, S.NoteSkipUms ? "skip ums" : null }.Where(x => x != null)), false),
            "Recording" => ($"Auto-stop {OnOff(S.AutoStop)} · {(S.PreferHeadset ? "headset mic" : S.MicDevice.Length > 0 ? MicName(S.MicDevice) : "default mic")}", false),
            "Appearance" => (S.Theme switch { "light" => "Light", "dark" => "Dark", _ => "Match the system" }, false),
            "Sync & backup" => (S.SyncFile.Length == 0 ? "Sync off" : "Sync on", false),
            StoragePage => (S.AudioKeepDays switch { 0 => "Audio not saved", int.MaxValue => "Audio kept forever", var d => $"Audio kept {d} days" }, false),
            "AI assistants" => ($"Read my notes: {OnOff(S.NotesMcp)}", false),
            "About" => ("Tokalot " + Updater.CurrentVersion, false),
            _ => ("", false),
        };
    }

    // ---------- Privacy ----------

    /** The privacy levels and the switches they set, on Settings › Privacy and the welcome. */
    private void BuildPrivacy(StackPanel col)
    {
        var level = Privacy.Current(S);
        var rows = Enum.GetValues<Privacy.Level>()
            .Select(l => (Control)Ui.Choice(Privacy.Label(l), !ModelManager.Supported && l == Privacy.Level.Private ? "Speech recognition is off. Typing and swipe stay on this device." : Privacy.Blurb(l), level == l, () => { if (level != l) SetLevel(l); }))
            .ToList();
        if (level == null) rows.Add(Ui.Choice("Custom", "Your own mix of the switches below.", true, () => { }));
        col.Children.Add(Ui.List(rows.ToArray()));
        col.Children.Add(Spaced(Ui.Text("What's on", 14, C.Sub), 4, 16, 0, 8));
        col.Children.Add(Ui.List(Privacy.Here
            .Select(w => (Control)Ui.SettingRow(w.Title, !ModelManager.Supported && w.Title == "Cloud speech to text" ? "Turn off to disable dictation." : w.Note, Ui.Switch(w.IsOn(S), v => { w.Set(S, v); PrivacyChanged(); })))
            .ToArray()));
    }

    /** Sent reports (every line of each one that left this computer) and Send to developer for the app's log. */
    private void BuildReports(StackPanel col)
    {
        var sent = Reports.SentList();
        var list = new StackPanel { IsVisible = false, Margin = new Thickness(0, 8, 0, 0) };
        if (sent.Count == 0) list.Children.Add(Spaced(Ui.Text("Nothing has been sent from this computer. When Send problem reports is on, each report shows here with every line that went.", 13, C.Sub), 4, 0, 0, 0));
        foreach (var r in sent)
        {
            var body = new Border
            {
                Background = C.Field, CornerRadius = new CornerRadius(14), Padding = new Thickness(12), MaxHeight = 320, IsVisible = false, Margin = new Thickness(0, 4, 0, 8),
                Child = new ScrollViewer
                {
                    VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
                    Content = new SelectableTextBlock { Text = r.Text, TextWrapping = TextWrapping.Wrap, FontSize = 11.5, Foreground = C.Sub, FontFamily = new FontFamily("monospace"), Margin = new Thickness(0, 0, 12, 0) },
                },
            };
            list.Children.Add(Ui.List(Ui.LinkRow(r.Title, r.At.ToString("MMM d, h:mm tt", System.Globalization.CultureInfo.InvariantCulture), () => body.IsVisible = !body.IsVisible)));
            list.Children.Add(body);
        }
        if (sent.Count > 0) list.Children.Add(Spaced(Ui.Button("Clear list", () => { Reports.ClearSent(); Render(); }), 0, 4, 0, 0));
        col.Children.Add(Spaced(Ui.List(
            Ui.LinkRow("Sent reports", sent.Count == 0 ? "None sent from this computer yet" : $"{sent.Count} sent from this computer. See every line.", () => list.IsVisible = !list.IsVisible),
            Ui.LinkRow("Send the app log to the developer", "For a problem that's hard to explain: times, settings names and errors, never what you said", async () =>
            {
                if (!await Ui.Dialog(this, "Tokalot's log goes to the developer as an anonymous problem report: start-ups, timings, settings names and errors. Never what you said or pasted. You'll see it under Sent reports.", "Send", title: "Send the log?")) return;
                var ok = await Reports.SendLog("App log", Reports.ReadLog());
                await Ui.Dialog(this, ok ? "Log sent. Thank you!" : "Couldn't send it just now. Try again when you're online.", cancel: null);
                if (ok) Render();
            })), 0, 12, 0, 0));
        col.Children.Add(list);
    }

    private async void SetLevel(Privacy.Level l)
    {
        var days = Privacy.KeepDays(l);
        if (days < S.AudioKeepDays && AudioStore.TotalBytes() > 0 && !await Ui.Dialog(this,
                days == 0 ? $"{Privacy.Label(l)} doesn't keep recordings. Delete all saved recordings now? Transcripts stay."
                    : $"{Privacy.Label(l)} keeps recordings for {days} days. Delete older ones now? Transcripts stay.", "Delete")) return;
        Privacy.Apply(S, l);
        PrivacyChanged();
    }

    /** After a privacy switch changed: on-device speech needs its model, so the download starts if it isn't here. */
    private void PrivacyChanged()
    {
        S.Save();
        if (ModelManager.Supported && S.Stt == "LOCAL" && !ModelManager.IsReady && modelDownloading == null) StartDownload(ModelManager.Of(S.LocalModel));
        else Render();
    }

    /** How long recordings are kept, on Recordings & usage and on Privacy. */
    private Border KeepList() =>
        Ui.List(new[] { (0, "Don't save audio"), (7, "Keep 7 days"), (30, "Keep 30 days"), (int.MaxValue, "Keep forever") }
            .Select(t => (Control)Ui.Choice(t.Item2, "", S.AudioKeepDays == t.Item1, async () =>
            {
                if (t.Item1 < S.AudioKeepDays && AudioStore.TotalBytes() > 0 && !await Ui.Dialog(this,
                        t.Item1 == 0 ? "Delete all saved recordings now? Transcripts stay."
                            : $"Delete recordings older than {t.Item1} days now? Transcripts stay.", "Delete")) return;
                S.AudioKeepDays = t.Item1; S.Save();
                _ = Task.Run(() => AudioStore.Prune(t.Item1)).ContinueWith(_ => Dispatcher.UIThread.Post(Render));
                Render();
            })).ToArray());

    // ---------- Welcome ----------

    /** 0: pick a level, 1: setup. */
    private int welcomeStep;

    /**
     * Whether the first-run welcome shows instead of the page: only on a new install (no settings file when
     * Tokalot started). Someone who updated keeps their settings and gets one Home card about the levels instead.
     */
    private bool WelcomeDue()
    {
        if (S.WelcomeDone || ShotMode) return false;
        if (!S.Fresh) { S.WelcomeDone = true; S.Save(); return false; }
        if (!S.WelcomeStarted)
        {
            // A new install starts on Everything on, the level picked when the welcome opens.
            S.WelcomeStarted = true;
            Privacy.Apply(S, Privacy.Level.Full);
            S.Save();
        }
        return true;
    }

    // ---------- What's new ----------

    /** The update the What's new card is about. Raise it (and change the slides) to show a new one. */
    private const string WhatsNewVersion = "whatsapp-1.35";
    private int whatsNewAt;

    private static string PasteKeys => OperatingSystem.IsMacOS() ? "⌘V" : "Ctrl+V";

    private static readonly (string Title, string Text)[] WhatsNewSlides =
    {
        ("WhatsApp chats on this computer", "Export a chat on your phone (in the chat, ⋮ › More › Export chat), get the .zip onto this computer and drag it onto Tokalot, or use Add a recording or chat on Notes. It lands on Home with every voice message transcribed where it was sent."),
        ("One message at a time", "In WhatsApp, right-click a message and pick Copy, then click Tokalot and press " + PasteKeys + ". It lands on Home. A voice message you saved can be dragged onto the window too."),
        ("New on your phone", "On Android, share an exported chat to Tokalot and it lands on Home the same way, and syncs here."),
    };

    /** Shown once on Home after updating (a new install skips it): a few short slides, Back / Next, then Done. */
    private void WhatsNewCard(StackPanel col)
    {
        if (S.WhatsNewSeen == WhatsNewVersion) return;
        if (S.Fresh && !S.WelcomeDone) return; // the welcome marks it seen
        void Close() { S.WhatsNewSeen = WhatsNewVersion; S.Save(); whatsNewAt = 0; Render(); }
        var at = Math.Clamp(whatsNewAt, 0, WhatsNewSlides.Length - 1);
        var (title, text) = WhatsNewSlides[at];
        var last = at == WhatsNewSlides.Length - 1;
        var left = at == 0
            ? Ui.Button("Skip", Close)
            : Ui.Button("Back", () => { whatsNewAt = at - 1; Render(); });
        var right = new List<Control>();
        if (last) right.Add(Spaced(Ui.Button("Get the Android app", () => Open(Updater.RepoUrl + "/releases/latest")), 0, 0, 8, 0));
        right.Add(last ? Ui.Button("Done", Close, filled: true) : Ui.Button("Next", () => { whatsNewAt = at + 1; Render(); }, filled: true));
        var c = Ui.Stack(
            Ui.Text($"WHAT'S NEW · {at + 1} OF {WhatsNewSlides.Length}", 11.5, C.Sub, bold: true),
            Spaced(Ui.Text(title, 16, bold: true), 0, 4, 0, 0),
            Spaced(Ui.Text(text, 14, C.Sub), 0, 4, 0, 12),
            Spread(left, right.ToArray()));
        col.Children.Add(Spaced(Ui.Card(c, 20), 0, 0, 0, 14));
    }

    private void FinishWelcome()
    {
        S.WelcomeDone = true;
        S.PrivacyCardSeen = true; // they've just picked a level
        S.WhatsNewSeen = WhatsNewVersion; // nothing is new on a new install
        S.Save();
        welcomeStep = 0;
        scroller.Offset = default;
        Render();
    }

    private void BuildWelcome(StackPanel col)
    {
        if (welcomeStep == 0)
        {
            col.Children.Add(Ui.Heading("Welcome to Tokalot", 36));
            col.Children.Add(Spaced(Ui.Text("How private should it be? Pick a level, and change any switch below if you like. You can change all of this later in Settings › Privacy.", 15, C.Sub), 0, 6, 0, 18));
            BuildPrivacy(col);
            var keep = S.AudioKeepDays switch
            {
                0 => "Recordings aren't saved.",
                int.MaxValue => "Recordings are kept until you delete them.",
                var d => $"Recordings are kept for {d} days, so you can play one back or transcribe it again.",
            };
            col.Children.Add(Spaced(Ui.Text(keep + " Change it in Settings › Privacy.", 13, C.Sub), 4, 8, 0, 0));
            col.Children.Add(Spaced(Ui.Text("Whatever you pick: no Tokalot account or server, your keys stay on this computer, and dictations go only to the services you choose.", 13, C.Sub), 4, 8, 0, 0));
            col.Children.Add(Spaced(Spread(Link("Skip setup", FinishWelcome), Ui.Button("Next", () => { welcomeStep = 1; scroller.Offset = default; Render(); }, filled: true)), 0, 22, 0, 0));
            return;
        }
        col.Children.Add(Ui.Heading("Set it up", 36));
        col.Children.Add(Spaced(Ui.Text(ModelManager.Supported ? $"Then hold {Host.Shortcut} in any app and talk." : "Open the keyboard and tap Mic to start or finish speaking.", 15, C.Sub), 0, 6, 0, 18));
        var rows = new List<Control>();
        PlatformSetupRows(rows);
        if (ModelManager.Supported && S.Stt == "LOCAL")
        {
            var active = ModelManager.Active;
            var text = active != null ? active.Label + " downloaded" : downloadPct != null ? $"Downloading {downloadPct}%" : downloadError != null ? "Failed: " + downloadError : "Speech to text runs on this computer.";
            var m = ModelManager.Of(S.LocalModel);
            rows.Add(Status("Offline model (" + m.Label + ")", active != null || downloadPct != null, text, text,
                active != null || downloadPct != null ? null : Ui.Button("Download", () => StartDownload(m), filled: true)));
        }
        if (ModelManager.Supported) rows.Add(Ui.SettingRow("Start at login", Startup.Supported ? $"Runs quietly in the {Host.TrayName} so {Host.Shortcut} always works." : "Not available in a test or development copy.",
            Ui.Switch(S.LaunchAtStartup, v => { S.LaunchAtStartup = v; S.Save(); Startup.Apply(v); })));
        col.Children.Add(Ui.List(rows.ToArray()));

        // The keys the chosen services need, pasted right here.
        foreach (var id in new[] { S.SttOption.Service, S.CleanupOption.Service }.Where(v => v != null).Select(v => v!).Distinct())
        {
            var (_, name, page) = Catalog.Services.First(v => v.Id == id);
            var (box, input) = Ui.Secret(S.Key(id), "Paste key");
            SaveWhenIdle(input, v => { S.SetKey(id, v); S.Save(); });
            var k = new StackPanel();
            k.Children.Add(Ui.Text(name + " key", 15.5, bold: true));
            k.Children.Add(Spaced(Ui.Text(id == "groq" ? "Free, and covers most people." : "Pay as you go, with your own account.", 13.5, C.Sub), 0, 2, 0, 0));
            var pageLink = Link("Get one at " + page, () => Open("https://" + page));
            pageLink.FontSize = 13;
            k.Children.Add(pageLink);
            k.Children.Add(Spaced(box, 0, 6, 0, 0));
            col.Children.Add(Spaced(Ui.Card(k, 20), 0, 12, 0, 0));
        }
        col.Children.Add(Spaced(Ui.Text("Anything you skip stays on Home under Finish setup.", 13, C.Sub), 4, 12, 0, 0));
        col.Children.Add(Spaced(Spread(Link("Back", () => { welcomeStep = 0; Render(); }), Ui.Button("Done", FinishWelcome, filled: true)), 0, 22, 0, 0));
    }

    /** One row of Settings › Setup: green when done, otherwise orange with what to do (and a command to copy, if any). */
    private Control Status(string title, bool done, string doneText, string notDone, Control? action = null, string? command = null)
    {
        var st = Ui.Text(done ? doneText : notDone, 13.5, done ? C.Good : C.Warn);
        if (title.StartsWith("Offline")) modelStatus = st;
        var texts = Ui.Stack(Ui.Text(title, 15.5), st);
        // What to type in a terminal to fix it, shown only while it needs fixing.
        if (!done && command != null) texts.Children.Add(Command(command));
        return Spaced(Spread(texts, action ?? new Border()), 20, 13, 16, 13);
    }

    private void BuildSettings(StackPanel col)
    {
        col.Children.Add(Ui.Heading("Settings"));
        col.Children.Add(new HeaderEnd());

        // --- Setup
        Section(col, "Setup");
        var active = ModelManager.Active;
        var modelText = active != null ? active.Label + " downloaded" : downloadPct != null ? $"Downloading {downloadPct}%" : downloadError != null ? "Failed: " + downloadError : "Not downloaded";
        var setup = new List<Control>();
        // The shortcut, pasting and microphone rows, which name this platform's own permissions.
        PlatformSetupRows(setup);
        setup.Add(Status("Speech-to-text key", S.CloudSttReady, "Added", "Add a Groq key below (free)"));
        if (ModelManager.Supported) setup.Add(Status("Offline backup model", active != null || downloadPct != null, modelText, modelText,
            active != null || downloadPct != null ? null : Ui.Button("Download", () => StartDownload(ModelManager.Of(S.LocalModel)))));
        if (ModelManager.Supported) setup.Add(Ui.SettingRow("Start at login", Startup.Supported ? $"Runs quietly in the {Host.TrayName} so {Host.Shortcut} always works." : "Not available in a test or development copy.",
            Ui.Switch(S.LaunchAtStartup, v => { S.LaunchAtStartup = v; S.Save(); Startup.Apply(v); })));
        col.Children.Add(Ui.List(setup.ToArray()));
        col.Children.Add(Spaced(Ui.Text(MicHelp, 13, C.Sub), 4, 8, 0, 0));

        // --- Privacy: the level, and every switch a level sets (see Privacy)
        Section(col, "Privacy");
        col.Children.Add(Spaced(Ui.Text("A level sets everything below at once. Then change any switch you like: a change made here or on another page shows up here too.", 14, C.Sub), 4, 0, 0, 10));
        BuildPrivacy(col);
        BuildReports(col);
        col.Children.Add(Spaced(Ui.Text("Keep recordings", 14, C.Sub), 4, 16, 0, 8));
        col.Children.Add(KeepList());
        col.Children.Add(Spaced(Ui.Text("At every level there's no Tokalot account, your keys stay on this computer, and dictations go only to the services you picked. Problem reports never include what you say.", 13, C.Sub), 4, 8, 0, 0));

        // --- Appearance
        Section(col, "Appearance");
        col.Children.Add(Ui.List(new[] { ("system", "Match system"), ("light", "Light"), ("dark", "Dark") }
            .Select(t => (Control)Ui.Choice(t.Item2, "", S.Theme == t.Item1, () =>
            {
                if (S.Theme == t.Item1) return;
                S.Theme = t.Item1; S.Save();
                App.Current.ApplyTheme();
            })).ToArray()));
        col.Children.Add(Spaced(Ui.Text("Accent color (voice bars, disc and edge tab)", 14, C.Sub), 4, 16, 0, 8));
        var swatches = new WrapPanel { Margin = new Thickness(4, 0, 0, 0) };
        foreach (var (name, argb) in Catalog.Accents)
        {
            var on = S.Accent == argb;
            var dot = new Border
            {
                Width = 32, Height = 32, CornerRadius = new CornerRadius(16), Background = C.Argb(argb), Margin = new Thickness(0, 0, 10, 0),
                BorderBrush = on ? C.Text : C.Pill, BorderThickness = new Thickness(on ? 3 : 1), Cursor = Cursors.Hand,
            };
            ToolTip.SetTip(dot, name);
            dot.OnClick(() => { S.Accent = argb; S.Save(); Render(); });
            swatches.Children.Add(Ui.Keys(dot, () => { S.Accent = argb; S.Save(); Render(); }, name + " accent"));
        }
        col.Children.Add(swatches);

        // --- Recording indicator
        Section(col, "Recording indicator");
        col.Children.Add(Ui.List(IndicatorView.Styles.Select(id => IndicatorRow(id)).ToArray()));
        var dockRow = Ui.Row(Ui.Text("Edge", 14, C.Sub));
        dockRow.Children[0].Margin = new Thickness(4, 0, 12, 0);
        foreach (var (id, label) in new[] { ("bottom", "Bottom"), ("left", "Left"), ("right", "Right") })
        {
            var b = Ui.Button(label, () =>
            {
                S.IndicatorDock = id;
                S.IndicatorAlong = 0.5;
                S.Save();
                App.Current.Controller?.RefreshIndicator();
                Render();
            }, filled: S.IndicatorDock == id);
            b.Margin = new Thickness(0, 0, 8, 0);
            dockRow.Children.Add(b);
        }
        if (S.IndicatorStyle != "ripple")
            dockRow.Children.Add(Ui.Button("Reset to default", () =>
            {
                S.IndicatorStyle = "ripple"; S.IndicatorDock = "bottom"; S.IndicatorAlong = 0.5; S.Save();
                App.Current.Controller?.RefreshIndicator();
                Render();
            }));
        col.Children.Add(Spaced(dockRow, 0, 12, 0, 0));
        col.Children.Add(Spaced(Ui.Text("Or drag the indicator itself to the bottom, left or right edge of your screen. On the sides it turns to face the screen.", 13, C.Sub), 4, 8, 0, 0));
        col.Children.Add(Spaced(Ui.List(Ui.SettingRow("Show when idle", "A slim bar stays on the edge between dictations. Click it to dictate, drag it to move it. Hidden while an app is full screen.",
            Ui.Switch(S.ShowIdleIndicator, v => { S.ShowIdleIndicator = v; S.Save(); App.Current.Controller?.RefreshIndicator(); }))), 0, 12, 0, 0));

        // --- Imports: every WhatsApp chat and big recording, how far it got, and what transcribes it
        Section(col, ImportsPage);
        ImportsSection(col);

        // --- Notes: the voice notes beta, and the defaults every note starts with (a note's ⋮ menu can change them)
        Section(col, NotesPage);
        var notesRows = new List<Control>
        {
            Ui.SettingRow("Notes", "A Notes page with the voice notes from your other devices (when sync is set up), and recordings you add here, like a WhatsApp voice message, transcribed into notes you can summarize.",
                Ui.Switch(S.NotesBeta, v => { S.NotesBeta = v; S.Save(); Render(); })),
        };
        if (S.NotesBeta)
        {
            notesRows.Add(Ui.SettingRow("Skip silence", "Jump over pauses with no talking. A note's ⋮ menu can change it for that note.",
                Ui.Switch(S.NoteSkipSilence, v => { S.NoteSkipSilence = v; S.Save(); })));
            notesRows.Add(Ui.SettingRow("Skip ums", "Jump over um, uh and the like. A note's ⋮ menu can change it for that note.",
                Ui.Switch(S.NoteSkipUms, v => { S.NoteSkipUms = v; S.Save(); })));
            notesRows.Add(Ui.SettingRow("Playback speed", "Also the speed button under a voice note.",
                MenuButton(NoteMedia.SpeedLabel(S.NoteSpeed), NoteMedia.WheelSpeeds.Select(NoteMedia.SpeedLabel).ToArray(),
                    Array.IndexOf(NoteMedia.WheelSpeeds, NoteMedia.NearestWheel(S.NoteSpeed)), i => { S.NoteSpeed = NoteMedia.WheelSpeeds[i]; S.Save(); Render(); })));
            notesRows.Add(Ui.SettingRow("Auto speed", "Speeds up where the talking is slow or drawn out and eases off where it's fast, aiming for the pace below. Never slower than 1×.",
                Ui.Switch(S.NoteAutoSpeed, v => { S.NoteAutoSpeed = v; S.Save(); Render(); })));
            if (S.NoteAutoSpeed)
                notesRows.Add(Ui.SettingRow("Auto speed aims for", "Words a minute.",
                    MenuButton($"{S.NoteTargetWpm} words a minute", NoteMedia.TargetWpm.Select(w => $"{w} words a minute").ToArray(),
                        Array.IndexOf(NoteMedia.TargetWpm, S.NoteTargetWpm), i => { S.NoteTargetWpm = NoteMedia.TargetWpm[i]; S.Save(); Render(); })));
            notesRows.Add(Ui.SettingRow("Summary length", "How long a note's summary starts out. Also on a note's Summary card.",
                MenuButton(NoteMedia.LevelNames[S.NoteSummaryLevel - 1], NoteMedia.LevelNames.ToArray(), S.NoteSummaryLevel - 1,
                    i => { S.NoteSummaryLevel = i + 1; S.Save(); Render(); })));
        }
        col.Children.Add(Ui.List(notesRows.ToArray()));

        // --- Recording
        Section(col, "Recording");
        col.Children.Add(Ui.List(
            Spaced(Ui.Stack(Ui.Text("How to dictate", 15.5),
                Ui.Text($"Hold {Host.Shortcut} while you talk and let go to paste. Or tap {Host.Shortcut} once for hands-free, then tap again to finish. Esc cancels.", 13.5, C.Sub)), 20, 13, 18, 13),
            Ui.SettingRow("Auto-stop after 30 s of silence", "Hands-free mode only. Long pauses to think are fine.",
                Ui.Switch(S.AutoStop, v => { S.AutoStop = v; S.Save(); })),
            Ui.SettingRow("Show words as I talk", "While you talk, the words that have come back so far show in the pill, a sentence or two at a time (with Transcribe while I talk on). The clean text is pasted when you finish.",
                Ui.Switch(S.LiveWords, v => { S.LiveWords = v; S.Save(); })),
            Ui.SettingRow("Hands-free reminder", "A short note above the indicator when hands-free starts. Its X turns this off.",
                Ui.Switch(!S.HideHandsFreeHint, v => { S.HideHandsFreeHint = !v; S.Save(); })),
            Ui.SettingRow("Sounds", "A soft tone when recording starts, stops, finishes or fails.",
                Ui.Switch(S.Sounds, v => { S.Sounds = v; S.Save(); if (v) Sounds.Play(Sounds.Kind.Done); Render(); })),
            Ui.SettingRow("Detect language automatically", "Off keeps it English-only, which is most accurate for English. The offline backup is English-only either way.",
                Ui.Switch(S.AutoLanguage, v => { S.AutoLanguage = v; S.Save(); }))));
        if (S.Sounds)
        {
            col.Children.Add(Spaced(Ui.Text("Sound style (click one to hear it)", 14, C.Sub), 4, 16, 0, 8));
            col.Children.Add(Ui.List(Tones.Sets.Select(t => (Control)Ui.Choice(t.Label, t.Note, Tones.Valid(S.SoundSet) == t.Id, () =>
            {
                Sounds.Play(Sounds.Kind.Start, t.Id);
                if (S.SoundSet == t.Id) return;
                S.SoundSet = t.Id; S.Save(); Render();
            })).ToArray()));
        }

        // --- Microphone
        Section(col, "Microphone");
        var mics = AllMics();
        var micRows = new List<Control>
        {
            Ui.SettingRow("Prefer a headset when one is connected", "A Bluetooth or wired headset's mic is used whenever it's connected, for dictation and voice notes. Otherwise the mic below.",
                Ui.Switch(S.PreferHeadset, v => { S.PreferHeadset = v; S.Save(); Render(); })),
            Ui.Choice("System default", "Whatever the system has set as the default microphone.", S.MicDevice.Length == 0, () => { S.MicDevice = ""; S.Save(); Render(); }),
        };
        foreach (var m in mics)
            micRows.Add(Ui.Choice(m.Name, m.Headset ? "Headset" : "", S.MicDevice == m.Id, () => { S.MicDevice = m.Id; S.Save(); Render(); }));
        if (S.MicDevice.Length > 0 && mics.All(m => m.Id != S.MicDevice))
            micRows.Add(Ui.Choice(S.MicDevice, "Not connected right now, so the default is used.", true, () => { }));
        col.Children.Add(Ui.List(micRows.ToArray()));

        // --- Speed
        Section(col, "Speed and bad signal");
        var speedRows = new List<Control>
        {
            Ui.SettingRow("Quick mode (beta)", "Skips the AI cleanup when a short dictation (20 words or fewer) has nothing for it to fix: no ums, corrections, repeats or spoken punctuation. " +
                "The text is tidied on this computer instead, which is instant. Email, snippets, the very casual style and your own instructions always go through the AI.",
                Ui.Switch(S.QuickSkip, v => { S.QuickSkip = v; S.Save(); })),
            Ui.SettingRow("Transcribe while I talk", "In a long dictation, what you've said so far is sent to the speech service each time you pause, so the wait at the end stays short. With Show words as I talk on, those words show in the pill at each pause. Needs a cloud speech service and AI cleanup.",
                Ui.Switch(S.LiveStt, v => { S.LiveStt = v; S.Save(); })),
            Ui.SettingRow("Prefer offline in weak signal",
                "Skips the cloud when there's no connection, or the speech service was slow to answer while you talked, and gives the cloud only a few seconds before switching to the offline model. Needs an offline model.",
                Ui.Switch(S.WeakSignal, v => { S.WeakSignal = v; S.Save(); })),
        };
        if (!ModelManager.Supported) speedRows.RemoveAt(speedRows.Count - 1);
        var timings = Dictation.Recent;
        speedRows.Add(Spaced(Ui.Stack(
            Ui.Text("Last dictations", 15.5),
            Ui.Text(timings.Length == 0 ? "Nothing yet since Tokalot started. Dictate something, then reopen Settings." : string.Join("\n", timings.Take(8)), 13, C.Sub)), 20, 13, 18, 13));
        col.Children.Add(Ui.List(speedRows.ToArray()));

        // --- Speech to text
        Section(col, "Speech to text");
        col.Children.Add(Ui.List(Catalog.Stt.Where(o => ModelManager.Supported || o.Id != "LOCAL").Select(o =>
        {
            var needsKey = o.Service != null && S.Key(o.Service).Length == 0;
            // The shared catalog says "this PC"; same thing, said for any computer.
            var note = o.Note.Replace("this PC", "this computer");
            return (Control)Ui.Choice(o.Label, note + (needsKey ? " Needs a key." : ""), S.Stt == o.Id, () => { S.Stt = o.Id; S.Save(); Render(); });
        }).ToArray()));
        if (S.Stt != "LOCAL") col.Children.Add(ModelField(S.SttModelPinned(S.SttOption), S.SttModel(S.SttOption), v => { S.SttModels[S.Stt] = v.Trim(); S.Save(); }));

        // --- Voice notes and chats: their own service, so a long chat can't use up the service you dictate with.
        Section(col, "Voice notes and WhatsApp chats");
        var dict = NoteImport.DictationService(S);
        var keep = dict != null ? $" Never {Catalog.SttById(dict).Label}, the service you dictate with, so a big chat can't use it up." : "";
        string PickNote(string id)
        {
            var others = new[] { "OPENAI", "GROQ" }.Where(o => o != id && o != dict).Select(o => "then " + Catalog.SttById(o).Label);
            var order = string.Join(", ", new[] { $"Your {Catalog.SttById(id).Label} key first" }.Concat(others).Append("then this computer")) + ".";
            return order + (id == dict ? " This is also your dictation service, so a big chat can use up its allowance or credit." : keep);
        }
        col.Children.Add(Ui.List(new (string Id, string Label, string Note)[]
        {
            ("", "Automatic", "Another key if you have one, otherwise this computer." + keep),
            ("OPENAI", "OpenAI", PickNote("OPENAI")),
            ("LOCAL", "On-device", "On this computer only. Free, private, no limits, slower."),
            ("GROQ", "Groq Whisper", PickNote("GROQ")),
        }.Where(o => ModelManager.Supported || o.Id is "GROQ" or "OPENAI").Select(o =>
        {
            var service = o.Id is "" or "LOCAL" ? null : Catalog.SttById(o.Id).Service;
            var needsKey = service != null && S.Key(service).Length == 0;
            var note = ModelManager.Supported ? o.Note : o.Id == "GROQ"
                ? "Use Groq for imports. Large chats can use up your dictation allowance." : "Use your OpenAI key for imports.";
            return (Control)Ui.Choice(o.Label, note + (needsKey ? " Needs a key." : ""), S.ImportStt == o.Id, () => { S.ImportStt = o.Id; S.Save(); Render(); });
        }).ToArray()));

        if (ModelManager.Supported)
        {
            // --- Offline model
            Section(col, "Offline model");
            col.Children.Add(Ui.List(ModelManager.All.Select(m =>
            {
                var state = modelDownloading == m ? "Downloading…"
                    : ModelManager.IsDownloaded(m) ? "Downloaded"
                    : modelDownloading == null && downloadError != null && S.LocalModel == m.Id ? "Download failed: " + downloadError
                    : "Click to download";
                return (Control)Ui.Choice(m.Label, m.Note + "\n" + state, S.LocalModel == m.Id, () =>
                {
                    S.LocalModel = m.Id; S.Save();
                    if (!ModelManager.IsDownloaded(m)) StartDownload(m); else Render();
                });
            }).ToArray()));
            modelProgress = Ui.Text(modelDownloading != null ? $"Downloading {modelDownloading.Label}: {downloadPct ?? 0}%" : "", 13, C.Sub);
            if (modelDownloading != null) col.Children.Add(Spaced(modelProgress, 4, 8, 0, 0));
            var others = ModelManager.All.Where(m => m.Id != S.LocalModel && m != modelDownloading && ModelManager.IsDownloaded(m)).ToArray();
            if (others.Length > 0)
                col.Children.Add(Spaced(Ui.Button($"Remove the others ({others.Sum(m => m.Size) / 1_000_000} MB)", () =>
                {
                    foreach (var m in others) ModelManager.Delete(m);
                    Render();
                }), 0, 10, 0, 0));

        }

        // --- Cleanup
        Section(col, "AI cleanup");
        col.Children.Add(Ui.List(Catalog.Cleanup.Select(o =>
        {
            var needsKey = o.Service != null && S.Key(o.Service).Length == 0;
            return (Control)Ui.Choice(o.Label, o.Note + (needsKey ? " Needs a key." : ""), S.Cleanup == o.Id, () => { S.Cleanup = o.Id; S.Save(); Render(); });
        }).ToArray()));
        if (S.Cleanup != "OFF")
        {
            col.Children.Add(ModelField(S.CleanupModelPinned(S.CleanupOption), S.CleanupModel(S.CleanupOption), v => { S.CleanupModels[S.Cleanup] = v.Trim(); S.Save(); }));
            var result = Ui.Text("", 14.5, C.Sub);
            col.Children.Add(Spaced(Ui.Button("Test cleanup", () => TestCleanup(result)), 0, 12, 0, 0));
            col.Children.Add(Spaced(result, 0, 8, 0, 0));
        }
        col.Children.Add(Spaced(Ui.Text("If your chosen provider fails or hits a limit, Tokalot tries another provider you have a key for, then falls back to offline.", 13, C.Sub), 4, 8, 0, 0));

        // --- Keys
        Section(col, "API keys");
        var keys = new StackPanel();
        foreach (var (id, name, page) in Catalog.Services)
        {
            var (box, input) = Ui.Secret(S.Key(id), "Paste key");
            SaveWhenIdle(input, v => { S.SetKey(id, v); S.Save(); });
            var pageLink = Link("Get one at " + page, () => Open("https://" + page));
            pageLink.FontSize = 13;
            keys.Children.Add(Spaced(Ui.Text(name, 15.5, bold: true), 0, keys.Children.Count == 0 ? 0 : 16, 0, 0));
            keys.Children.Add(pageLink);
            keys.Children.Add(Spaced(box, 0, 6, 0, 0));
        }
        col.Children.Add(Ui.Card(keys, 20));
        col.Children.Add(Spaced(Ui.Text(KeyStore.Where, 13, C.Sub), 4, 8, 0, 0));

        // --- Recordings
        Section(col, "Recordings");
        col.Children.Add(KeepList());
        var mb = AudioStore.TotalBytes() / 1_048_576.0;
        col.Children.Add(Spaced(Spread(Ui.Text(FormattableString.Invariant($"Using {mb:0.0} MB"), 14, C.Sub), Ui.Button("Delete all", async () =>
        {
            if (!await Ui.Dialog(this, "Delete all saved recordings? Transcripts stay.", "Delete")) return;
            Player.Stop(false);
            AudioStore.Prune(0);
            Render();
        })), 4, 10, 0, 0));

        // --- Sync (optional)
        Section(col, "Sync");
        BuildSync(col);

        // --- AI assistants (optional)
        Section(col, "AI assistants");
        var mcpInfo = Ui.Button("", () => _ = Ui.Dialog(this, NotesMcp.Help, "Got it", cancel: null, title: "Connect an AI assistant"), icon: "info", bare: true);
        mcpInfo.Margin = new Thickness(0, 0, 8, 0);
        ToolTip.SetTip(mcpInfo, "How to connect an AI assistant");
        Avalonia.Automation.AutomationProperties.SetName(mcpInfo, "How to connect an AI assistant");
        col.Children.Add(Ui.List(
            Ui.SettingRow("Let AI assistants read my notes", "Off by default. Claude Desktop, Claude Code and other MCP apps on this computer can search and read your voice notes. Read-only.",
                Ui.Row(mcpInfo, Ui.Switch(S.NotesMcp, v => { S.NotesMcp = v; S.Save(); Render(); })))));
        if (S.NotesMcp)
            col.Children.Add(Spaced(Ui.Row(Ui.Button("Copy setup", () => { _ = TextInjector.Copy(NotesMcp.Config(NotesMcp.Exe)); Toast("Copied"); }, icon: "copy")), 0, 12, 0, 0));

        // --- Backup
        Section(col, "Backup");
        bool withAudio = false, withKeys = false;
        col.Children.Add(Ui.List(
            Ui.SettingRow("Include recordings", "Makes the file much bigger.", Ui.Switch(false, v => withAudio = v)),
            Ui.SettingRow("Include API keys", "Only if you'll keep the file somewhere private. Anyone with the file could use your keys.", Ui.Switch(false, v => withKeys = v))));
        var backupRow = Ui.Row(Ui.Button("Back up…", () => DoBackup(withAudio, withKeys), filled: true), Ui.Button("Restore…", DoRestore));
        backupRow.Children[0].Margin = new Thickness(0, 0, 10, 0);
        col.Children.Add(Spaced(backupRow, 0, 12, 0, 0));
        col.Children.Add(Spaced(Ui.Text("Saves one .zip file wherever you choose: Documents, a cloud folder, a USB stick, etc. " + BackupNote, 13, C.Sub), 4, 8, 0, 0));

        // --- Usage
        Section(col, "Usage");
        var months = Usage.Recent();
        if (months.Count == 0) months.Add((DateTime.Now.ToString("MMMM yyyy", CultureInfo.InvariantCulture), Usage.This()));
        col.Children.Add(Ui.List(months.Select(mo =>
        {
            var (label, m) = mo;
            var box = new StackPanel { Margin = new Thickness(20, 15, 20, 15) };
            box.Children.Add(Spread(Ui.Text(label, 15.5, bold: true), Ui.Text(Ui.Money(m.Total), 15.5, bold: true)));
            box.Children.Add(Ui.Text($"{m.Dictations} dictations · {m.Words} words · {m.Local} offline", 13.5, C.Sub));
            foreach (var o in Catalog.Stt)
            {
                var s = m.SttSeconds.GetValueOrDefault(o.Id);
                if (s > 0) box.Children.Add(Ui.Text($"{o.Label}: {s / 60:0.0} min billed · {Ui.Money(m.SttCost(o.Id))}", 13.5, C.Sub));
            }
            foreach (var o in Catalog.Cleanup)
            {
                long i = m.TokensIn.GetValueOrDefault(o.Id), x = m.TokensOut.GetValueOrDefault(o.Id);
                if (i + x > 0) box.Children.Add(Ui.Text($"{o.Label}: {Ui.Compact(i)} in / {Ui.Compact(x)} out tokens · {Ui.Money(m.LlmCost(o.Id))}", 13.5, C.Sub));
            }
            return (Control)box;
        }).ToArray()));
        col.Children.Add(Spaced(Ui.Text("Estimated at each provider's paid list price. Free-tier usage actually costs $0. Check your provider's dashboard for real billing.", 13, C.Sub), 4, 8, 0, 0));

        // Words on every device that shares the sync file, from each device's own entry in it.
        if (Sync.AllDevices() is { } all)
        {
            var box = new StackPanel { Margin = new Thickness(20, 15, 20, 15) };
            box.Children.Add(Spread(Ui.Text("All your devices", 15.5, bold: true), Ui.Text($"{Ui.Compact(all.Total)} words", 15.5, bold: true)));
            box.Children.Add(Ui.Text($"{Ui.Compact(all.Month)} words this month", 13.5, C.Sub));
            foreach (var d in all.Each)
                box.Children.Add(Ui.Text($"{(d.Name.Length > 0 ? d.Name : "Unnamed device")}: {Ui.Compact(d.Words)} words · {d.Dictations} dictations", 13.5, C.Sub));
            col.Children.Add(Spaced(Ui.List((Control)box), 0, 12, 0, 0));
            col.Children.Add(Spaced(Ui.Text("Each device adds its own counts to the sync file when it syncs.", 13, C.Sub), 4, 8, 0, 0));
        }

        // --- About: the version and updates on one card, the links as rows on another, the privacy line under them.
        Section(col, "About");
        var about = new StackPanel();
        about.Children.Add(Ui.Text($"Tokalot for {Host.Name}", 17, bold: true));
        about.Children.Add(Ui.Text("Version " + Updater.CurrentVersion, 13.5, C.Sub));
        var status = Ui.Text("", 14, C.Sub);
        about.Children.Add(Spaced(status, 0, 12, 0, 0));
        about.Children.Add(Spaced(Ui.Button("Check for updates", async () =>
        {
            if (!Updater.CanUpdate) { status.Text = $"The {Host.Name} app doesn't update itself yet. Newer builds are on the GitHub page below."; return; }
            status.Text = "Checking…";
            var v = await App.Current.CheckForUpdates();
            status.Text = v != null ? $"Version {v} is available. See the banner on Home." : "You're up to date.";
        }), 0, 6, 0, 0));
        col.Children.Add(Ui.Card(about, 20));

        var licenses = new Border
        {
            Background = C.Field, CornerRadius = new CornerRadius(14), Padding = new Thickness(12), MaxHeight = 320, IsVisible = false, Margin = new Thickness(0, 8, 0, 0),
            Child = new ScrollViewer
            {
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
                Content = new SelectableTextBlock { Text = Licenses.Text, TextWrapping = TextWrapping.Wrap, FontSize = 12.5, Foreground = C.Sub, FontFamily = C.Sans, Margin = new Thickness(0, 0, 12, 0) },
            },
        };
        col.Children.Add(Spaced(Ui.List(
            Ui.LinkRow("Open-source licenses", "", () => licenses.IsVisible = !licenses.IsVisible),
            Ui.LinkRow("Source code", "github.com/sidewinderzz/tokalot", () => Open(Updater.RepoUrl)),
            Ui.LinkRow("Quit Tokalot", "", () => App.Current.Quit())), 0, 12, 0, 0));
        col.Children.Add(licenses);
        col.Children.Add(Spaced(Ui.Text("Your recordings, history and keys stay on this computer. Dictations go only to the speech and cleanup services you chose, with your own keys. No Tokalot accounts or tracking; problem reports, if on, are anonymous and never include your words. The " + Host.Shortcut + " listener only watches for that shortcut; it never records your typing.", 13, C.Sub), 4, 12, 0, 0));

        BuildPages(col);
    }

    private const string SyncInfo =
        "Tokalot keeps your dictionary, snippets, styles, instructions, voice notes, word stats and settings in one small file. Put that file in a folder you already sync, " +
        "such as Nextcloud, Google Drive, Dropbox or Syncthing, and point each of your devices at it. Each device reads the file and adds its own changes.\n\n" +
        "It's private. There is no Tokalot account and no Tokalot server. The file only goes where your own sync service takes it. " +
        "Recordings are never put in it, and your dictation history only if you turn on Include dictation history (the newest 1,000 dictations, as text). " +
        "A few settings stay on each device because they depend on it: the on-device model, how long recordings are kept, where the indicator sits " +
        "and starting with the computer.\n\n" +
        "API keys are left out unless you turn on Include API keys. The file isn't encrypted, so only do that if the folder is private to you. " +
        "You can stop syncing at any time; your settings stay on this device.";

    private static readonly FilePickerFileType SyncType = new("Tokalot sync file") { Patterns = new[] { "*.json" }, MimeTypes = new[] { "application/json" } };

    /** Optional: share dictionary, snippets, styles and instructions between devices through one file in a synced folder. */
    private void BuildSync(StackPanel col)
    {
        var info = Ui.Button("", () => _ = Ui.Dialog(this, SyncInfo, "Got it", cancel: null, title: "How sync works"), icon: "info", bare: true);
        ToolTip.SetTip(info, "How sync works");
        Avalonia.Automation.AutomationProperties.SetName(info, "How sync works");

        async void Use(string path)
        {
            S.SyncFile = path;
            S.Save();
            await Sync.Run();
            Render();
        }

        if (S.SyncFile.Length == 0)
        {
            var create = Ui.Button("Create a sync file", async () =>
            {
                try
                {
                    // No overwrite question is wanted (an existing sync file is joined, not replaced), but the system's
                    // save dialog may still ask; answering yes is fine, Tokalot reads the file before it writes.
                    var file = await StorageProvider.SaveFilePickerAsync(new FilePickerSaveOptions
                    {
                        Title = "Create a sync file", SuggestedFileName = Sync.FileName, DefaultExtension = "json", FileTypeChoices = new[] { SyncType }, ShowOverwritePrompt = false,
                    });
                    if (file?.TryGetLocalPath() is { } path) Use(path);
                }
                catch (Exception e) { await Ui.Dialog(this, "Couldn't open the file chooser: " + e.Message, cancel: null); }
            }, filled: true);
            var existing = Ui.Button("Use an existing sync file", async () =>
            {
                try
                {
                    var files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
                    {
                        Title = "Use an existing sync file", AllowMultiple = false, FileTypeFilter = new[] { SyncType },
                    });
                    if (files.Count > 0 && files[0].TryGetLocalPath() is { } path) Use(path);
                }
                catch (Exception e) { await Ui.Dialog(this, "Couldn't open the file chooser: " + e.Message, cancel: null); }
            });
            create.Margin = new Thickness(0, 0, 8, 0);
            var buttons = Ui.Row(create, existing);
            buttons.Margin = new Thickness(20, 0, 20, 16);
            col.Children.Add(Ui.Card(Ui.Stack(
                Ui.SettingRow("Sync settings between your devices", "Optional. Off.", info), buttons)));
            return;
        }

        var status = Ui.Text(Sync.Status(), 13.5, Sync.LastError != null ? C.Warn : C.Good);
        var where = Ui.Text(S.SyncFile, 13, C.Sub);
        where.TextTrimming = TextTrimming.CharacterEllipsis;
        where.TextWrapping = TextWrapping.NoWrap;
        var head = Spaced(Spread(Ui.Stack(Ui.Text("Sync settings between your devices", 15), status, where), info), 20, 14, 18, 14);
        col.Children.Add(Ui.List(
            head,
            Ui.SettingRow("Include API keys", "Off by default. The sync file isn't encrypted, so only turn this on if the folder is private to you.",
                Ui.Switch(S.SyncKeys, v => { S.SyncKeys = v; S.Save(); })),
            Ui.SettingRow("Include dictation history", "Off by default. Shares the text of your newest 1,000 dictations, so every device has the same history and stats. Recordings stay on each device.",
                Ui.Switch(S.SyncHistory, v => { S.SyncHistory = v; Sync.ForgetHistoryBasis(); S.Save(); }))));
        var now = Ui.Button("Sync now", async () => { await Sync.Run(); Render(); }, filled: true);
        var stop = Ui.Button("Stop syncing", async () =>
        {
            if (!await Ui.Dialog(this, "Stop syncing on this computer? The sync file and your settings here stay as they are.", "Stop syncing")) return;
            S.SyncFile = "";
            S.SyncKeys = false;
            S.SyncHistory = false;
            Sync.Forget();
            S.Save();
            Render();
        });
        now.Margin = new Thickness(0, 0, 8, 0);
        col.Children.Add(Spaced(Ui.Row(now, stop), 0, 12, 0, 0));
    }

    /** One choosable indicator style with a live preview on a little dark "screen". */
    private Control IndicatorRow(string id)
    {
        var (name, desc) = IndicatorView.Info(id);
        var selected = S.IndicatorStyle == id;
        var start = DateTime.UtcNow;
        var view = new IndicatorView
        {
            Look = id, Dock = "bottom", Scale = 0.85, CurrentMode = IndicatorView.Mode.Listening, Frozen = PreviewsStill,
            VerticalAlignment = VerticalAlignment.Bottom, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 0, 0, 8),
            Level = () =>
            {
                // A made-up voice so the preview moves like real speech.
                double t = (DateTime.UtcNow - start).TotalSeconds + id.Length;
                double syl = Math.Max(0, Math.Sin(t * Math.PI * 2 * 2.4));
                double talking = Math.Sin(t * Math.PI * 2 * 0.21 + 0.6) > -0.35 ? 1 : 0.06;
                double v = (0.3 + 0.7 * syl * syl) * talking * (0.8 + 0.2 * Math.Sin(t * 7.3));
                return (float)(v * v / 8);
            },
        };
        previews.Add(view);
        var screen = new Grid { Width = 150, Height = 66, ClipToBounds = true };
        screen.Children.Add(new Border { Background = C.Hex("#1F2023"), CornerRadius = new CornerRadius(10) });
        screen.Children.Add(new Border { Background = C.Hex("#141416"), Height = 8, VerticalAlignment = VerticalAlignment.Bottom, CornerRadius = new CornerRadius(0, 0, 10, 10) });
        screen.Children.Add(view);

        var dot = new Border
        {
            Width = 20, Height = 20, CornerRadius = new CornerRadius(10), VerticalAlignment = VerticalAlignment.Center,
            Background = selected ? C.Text : C.Card, BorderBrush = C.Pill, BorderThickness = new Thickness(selected ? 0 : 2), Margin = new Thickness(0, 0, 16, 0),
        };
        var title = Ui.Row(Ui.Text(name, 15.5, bold: selected));
        if (id == "ripple")
        {
            var badge = new Border { Background = C.Field, CornerRadius = new CornerRadius(8), Padding = new Thickness(8, 1, 8, 2), Margin = new Thickness(10, 0, 0, 0), Child = Ui.Text("Default", 11.5, C.Sub) };
            title.Children.Add(badge);
        }
        var texts = Ui.Stack(title, Ui.Text(desc, 13, C.Sub));
        texts.VerticalAlignment = VerticalAlignment.Center;
        texts.Margin = new Thickness(18, 0, 0, 0);

        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.Children.Add(dot);
        Grid.SetColumn(screen, 1); g.Children.Add(screen);
        Grid.SetColumn(texts, 2); g.Children.Add(texts);
        var row = new Border { Padding = new Thickness(20, 12, 20, 12), Child = g, Background = Brushes.Transparent, Cursor = Cursors.Hand };
        row.OnEnter(() => row.Background = C.Hover);
        row.OnLeave(() => row.Background = Brushes.Transparent);
        void Pick()
        {
            S.IndicatorStyle = id;
            S.Save();
            App.Current.Controller?.RefreshIndicator();
            Render();
        }
        row.OnClick(Pick);
        return Ui.Keys(row, Pick, name);
    }

    /** pinned: the name typed here ("" = automatic); inUse: the model dictation uses right now. */
    private static Control ModelField(string pinned, string inUse, Action<string> save)
    {
        var (box, input) = Ui.Field(pinned, "Automatic: " + inUse);
        SaveWhenIdle(input, save); // empty = automatic: the newest model
        return Spaced(Ui.Stack(Spaced(Ui.Text("Model: leave blank to always use the newest (checked daily), or type a name to keep one", 13, C.Sub), 4, 10, 0, 4), box), 0, 0, 0, 0);
    }

    private async void TestCleanup(TextBlock result)
    {
        const string sample = "um so i was thinking uh we could meet on tuesday no wait wednesday at the the office around 3 and bring three things one the contract two the laptop three the charger";
        result.Text = "Testing…";
        var sw = Stopwatch.StartNew();
        try
        {
            var r = await Task.Run(() => Cleanup.Run(S, S.CleanupOption, sample, false, Catalog.CategoryById("OTHER"), null));
            result.Text = $"“{r.Text}”\n{sw.ElapsedMilliseconds} ms";
        }
        catch (Exception e)
        {
            result.Text = "Failed: " + e.Message;
        }
    }

    private void StartDownload(LocalModel m)
    {
        if (modelDownloading != null) { Toast($"Wait for the {modelDownloading.Label} download to finish"); Render(); return; }
        modelDownloading = m;
        downloadPct = 0;
        downloadError = null;
        Render();
        var progress = new Progress<int>(p =>
        {
            downloadPct = p;
            if (modelStatus != null) modelStatus.Text = $"Downloading {p}%";
            if (modelProgress != null) modelProgress.Text = $"Downloading {m.Label}: {p}%";
        });
        Task.Run(() => ModelManager.Download(m, progress)).ContinueWith(t => Dispatcher.UIThread.Post(() =>
        {
            modelDownloading = null;
            downloadPct = null;
            downloadError = t.Result;
            Render();
        }));
    }

    private static readonly FilePickerFileType ZipType = new("Zip file") { Patterns = new[] { "*.zip" }, MimeTypes = new[] { "application/zip" } };

    internal void ShowToast(string msg) => Toast(msg);

    private bool busy; // a backup or restore is running

    private async void DoBackup(bool withAudio, bool withKeys)
    {
        if (busy) return;
        string? path;
        try
        {
            var file = await StorageProvider.SaveFilePickerAsync(new FilePickerSaveOptions
            {
                Title = "Back up Tokalot",
                SuggestedFileName = $"tokalot-desktop-backup-{DateTime.Now:yyyy-MM-dd}.zip", DefaultExtension = "zip", FileTypeChoices = new[] { ZipType },
            });
            path = file?.TryGetLocalPath();
        }
        catch (Exception e)
        {
            await Ui.Dialog(this, "Couldn't open the file chooser: " + e.Message, cancel: null);
            return;
        }
        if (path == null) return;
        busy = true;
        Toast("Backing up…");
        try
        {
            // Zipping recordings can take a while; keep the window (and Ctrl+Super) responsive.
            var s = await Task.Run(() => Backup.Write(path, withAudio, withKeys));
            Toast($"Backed up {s.Entries} dictations" + (s.Recordings > 0 ? $" and {s.Recordings} recordings" : ""));
        }
        catch (Exception e)
        {
            await Ui.Dialog(this, "Backup failed: " + e.Message, cancel: null);
        }
        finally { busy = false; }
    }

    private async void DoRestore()
    {
        if (busy) return;
        if (!await Ui.Dialog(this,
                "This replaces your current settings, dictionary, snippets and history with the backup's. API keys on this computer are kept unless the backup includes keys.",
                "Restore", title: "Restore from backup?")) return;
        string? path;
        try
        {
            var files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
            {
                Title = "Restore from backup", AllowMultiple = false, FileTypeFilter = new[] { new FilePickerFileType("Tokalot backup") { Patterns = new[] { "*.zip" } } },
            });
            path = files.Count > 0 ? files[0].TryGetLocalPath() : null;
        }
        catch (Exception e)
        {
            await Ui.Dialog(this, "Couldn't open the file chooser: " + e.Message, cancel: null);
            return;
        }
        if (path == null) return;
        busy = true;
        Toast("Restoring…");
        try
        {
            Player.Stop(false);
            var s = await Task.Run(() => Backup.Restore(path));
            // The theme may have changed, which rebuilds the window: finish up on the app, not on this (old) window.
            App.Current.AfterRestore($"Restored {s.Entries} dictations");
        }
        catch (Exception e)
        {
            await Ui.Dialog(this, "Restore failed: " + e.Message, cancel: null);
        }
        finally { busy = false; }
    }
}
