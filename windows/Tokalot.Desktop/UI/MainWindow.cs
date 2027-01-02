using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Shell;
using System.Windows.Threading;
using Tokalot.Desktop.Core;
using Tokalot.Desktop.Platform;

namespace Tokalot.Desktop.UI;

/** The settings and history window. Closing it leaves Tokalot running in the tray. */
public sealed class MainWindow : Window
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
    private readonly TextBox search;
    private readonly Border searchBox;
    private StackPanel? historyBox;
    /** The Notes search box, kept across redraws so typing isn't interrupted, and what the Notes list shows. */
    private readonly TextBox notesSearch;
    private readonly Border notesSearchBox;
    private NoteFind.Filter notesFilter = new();
    private TextBlock? bannerText;
    /** The theme this window was built with (see onSync). */
    private readonly string shownTheme = Settings.Current.Theme;
    /** The update line in Settings › About, which shows the download progress too. */
    private TextBlock? settingsUpdateText;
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
    private readonly Border playerHost = new() { Visibility = Visibility.Collapsed };
    /** Floating over the bottom of the page: "Back to playing" on a note, "Note deleted · Undo" after a delete. */
    private readonly Border followChip, undoBar;
    private readonly DispatcherTimer noteTimer;
    private readonly Action<bool> onSync;

    private static Settings S => Settings.Current;

    /**
     * Saves settings once typing in a box pauses, rather than on every keystroke (each save rewrites the file
     * and nudges sync). Leaving or closing the window saves at once.
     */
    private static DispatcherTimer? saveTimer;
    private static void SaveSoon()
    {
        saveTimer ??= new DispatcherTimer(TimeSpan.FromMilliseconds(700), DispatcherPriority.Background, (_, _) => SaveNow(), Dispatcher.CurrentDispatcher);
        saveTimer.Stop();
        saveTimer.Start();
    }
    private static void SaveNow()
    {
        if (saveTimer is not { IsEnabled: true }) return;
        saveTimer.Stop();
        S.Save();
    }

    /** History often changes a few times in a row for one dictation; Home is rebuilt once for the lot. */
    private readonly DispatcherTimer historyTimer;

    /** The strip at the top you drag the window by; the minimize and close buttons sit in its right end. */
    private const double CaptionHeight = 32;
    /** Sizes were carried over from the phone app and read large on a monitor, so the whole window is drawn a bit smaller. */
    private const double UiScale = 0.9;

    public MainWindow()
    {
        Title = "Tokalot";
        // Never open larger than the screen: the title strip with Close must stay reachable.
        var area = SystemParameters.WorkArea;
        Width = Math.Min(1040, area.Width); Height = Math.Min(760, area.Height);
        MinWidth = Math.Min(760, Width); MinHeight = Math.Min(520, Height);
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Background = C.Bg;
        FontFamily = C.Sans;
        try { Icon = BitmapFrame.Create(new Uri("pack://application:,,,/Assets/icon.png")); } catch { }
        // No system title bar: the app draws to the top edge. Resizing, snapping and double-click to maximize still work.
        WindowChrome.SetWindowChrome(this, new WindowChrome
        {
            // Windows adds the top resize border to the caption, so take it off to match the drawn strip.
            CaptionHeight = CaptionHeight * UiScale - 6, ResizeBorderThickness = new Thickness(6), GlassFrameThickness = new Thickness(1),
            CornerRadius = new CornerRadius(0), UseAeroCaptionButtons = false,
        });

        (searchBox, search) = Ui.Field("", "Search your dictations");
        search.TextChanged += (_, _) =>
        {
            if (wideLayout && CurrentPage == Page.Home && openNoteId == null) { var caret = search.CaretIndex; Render(); search.Focus(); search.CaretIndex = caret; }
            else FillHistory();
        };
        (notesSearchBox, notesSearch) = Ui.Field("", "Search notes: words, titles or tags");
        notesSearch.TextChanged += (_, _) =>
        {
            notesFilter = notesFilter with { Query = notesSearch.Text.Trim() };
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

        // Sidebar | content
        var root = new Grid { Background = C.Bg, LayoutTransform = new ScaleTransform(UiScale, UiScale) };
        root.Resources[typeof(System.Windows.Controls.Primitives.ScrollBar)] = Ui.ScrollBarStyle();
        root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(232) });
        root.ColumnDefinitions.Add(new ColumnDefinition());
        root.Children.Add(Sidebar());
        var contentGrid = new Grid { Margin = new Thickness(0, CaptionHeight, 0, 0) };
        contentGrid.RowDefinitions.Add(new RowDefinition());
        contentGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        scroller.PreviewMouseWheel += PassWheelToPage;
        contentGrid.Children.Add(scroller);
        Grid.SetRow(playerHost, 1);
        contentGrid.Children.Add(playerHost);
        contentGrid.Children.Add(toast);
        followChip = Ui.Stadium(new Border
        {
            Background = C.Text, Padding = new Thickness(16, 8, 16, 8), Cursor = Cursors.Hand, Visibility = Visibility.Collapsed,
            Child = Ui.Text("Back to playing", 13.5, C.Card), HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom,
            Margin = new Thickness(0, 0, 0, 16), Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 12, ShadowDepth = 2, Opacity = 0.3 },
        });
        followChip.MouseLeftButtonUp += (_, _) => NoteFollowAgain();
        contentGrid.Children.Add(Ui.Keys(followChip, NoteFollowAgain, "Back to playing"));
        var undo = Ui.Text("Undo", 13.5, C.Hex("#6EA8FE"), bold: true);
        undo.Margin = new Thickness(18, 0, 0, 0);
        undo.Cursor = Cursors.Hand;
        undo.MouseLeftButtonUp += (_, _) => UndoDelete();
        undoBar = Ui.Stadium(new Border
        {
            Background = new SolidColorBrush(Color.FromArgb(0xEE, 0x1C, 0x1C, 0x1E)), Padding = new Thickness(18, 9, 18, 9), Visibility = Visibility.Collapsed,
            Child = Ui.Row(Ui.Text("Note deleted", 13.5, Brushes.White), Ui.Keys(undo, UndoDelete, "Undo")),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(0, 0, 0, 28),
        });
        contentGrid.Children.Add(undoBar);
        // Scrolling by hand stops the note page following the word being played.
        scroller.PreviewMouseWheel += (_, _) => NoteUnfollow();
        scroller.PreviewTouchDown += (_, _) => NoteUnfollow();
        scroller.PreviewMouseLeftButtonDown += (_, e) =>
        {
            for (var d = e.OriginalSource as DependencyObject; d != null && d != scroller; d = d is Visual ? VisualTreeHelper.GetParent(d) : LogicalTreeHelper.GetParent(d))
                if (d is System.Windows.Controls.Primitives.ScrollBar) { NoteUnfollow(); return; }
        };
        scroller.PreviewKeyDown += (_, e) =>
        {
            if (e.Key is Key.PageUp or Key.PageDown or Key.Home or Key.End or Key.Up or Key.Down && Keyboard.FocusedElement is not System.Windows.Controls.Primitives.TextBoxBase) NoteUnfollow();
        };
        Grid.SetColumn(contentGrid, 1);
        root.Children.Add(contentGrid);
        var caption = CaptionButtons();
        Grid.SetColumn(caption, 1);
        root.Children.Add(caption);
        Content = root;
        // A maximized window hangs a few pixels past the screen edge; pull the content back in.
        StateChanged += (_, _) => root.Margin = new Thickness(WindowState == WindowState.Maximized ? 7 : 0);

        historyTimer = new DispatcherTimer(TimeSpan.FromMilliseconds(120), DispatcherPriority.Background, (_, _) =>
        {
            historyTimer!.Stop();
            if (CurrentPage == Page.Home && openNoteId == null) FillHistory();
        }, Dispatcher);
        historyTimer.Stop();
        onHistory = () => Dispatcher.BeginInvoke(() => { historyTimer.Stop(); historyTimer.Start(); });
        onPlayer = () => Dispatcher.BeginInvoke(() => { if (CurrentPage == Page.Home && openNoteId == null) FillHistory(); });
        History.Changed += onHistory;
        Player.Changed += onPlayer;
        Closed += (_, _) => { History.Changed -= onHistory; Player.Changed -= onPlayer; Player.Stop(false); historyTimer.Stop(); SaveNow(); };
        noteTimer = new DispatcherTimer(TimeSpan.FromMilliseconds(50), DispatcherPriority.Normal, (_, _) => NoteTick(), Dispatcher);
        noteTimer.Stop();
        NotePlayer.Changed += NotePlayerChanged;
        Closed += (_, _) => { NotePlayer.Changed -= NotePlayerChanged; NotePlayer.Stop(false); noteTimer.Stop(); CommitDelete(); };
        Deactivated += (_, _) => SaveNow();
        SourceInitialized += (_, _) => DarkTitleBar();
        Activated += (_, _) => Sync.Queue();
        // A sync that changed nothing only updates the status line on Settings: not worth taking the cursor out of a box being typed in.
        onSync = changed => Dispatcher.BeginInvoke(() =>
        {
            // The theme may have come in from another device; changing it rebuilds this window.
            if (changed && S.Theme != shownTheme) { App.Current.ApplyTheme(); return; }
            if (changed || CurrentPage == Page.Stats || (CurrentPage == Page.Settings && Keyboard.FocusedElement is not System.Windows.Controls.Primitives.TextBoxBase)) Render();
        });
        Sync.Finished += onSync;
        Closed += (_, _) => Sync.Finished -= onSync;
        onNoteImport = () => Dispatcher.BeginInvoke(() => { if (CurrentPage is Page.Notes or Page.Home || (CurrentPage == Page.Settings && settingsPage == ImportsPage)) Render(); });
        NoteImport.Changed += onNoteImport;
        Closed += (_, _) => NoteImport.Changed -= onNoteImport;
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.F && Keyboard.Modifiers == ModifierKeys.Control)
            {
                e.Handled = true;
                if (CurrentPage != Page.Home) Go(Page.Home);
                search.Focus();
            }
            else if (e.Key == Key.Escape && (editing != null || editingNew)) { e.Handled = true; editing = null; editingNew = false; Render(); }
            else if (e.Key == Key.Escape && openNoteId != null) { e.Handled = true; CloseNote(); }
            else if (e.Key == Key.Escape && CurrentPage == Page.Home && search.Text.Length > 0) { e.Handled = true; search.Text = ""; }
        };
        // A WhatsApp chat export, a voice message or copied text dropped anywhere on the window, or pasted with Ctrl+V
        // when no text box has the cursor, goes on Home.
        AllowDrop = true;
        PreviewDragOver += (_, e) =>
        {
            if (e.OriginalSource is DependencyObject d && FindTextBox(d) != null) return; // a text box takes its own drops
            e.Effects = e.Data.GetDataPresent(DataFormats.FileDrop) || e.Data.GetDataPresent(DataFormats.UnicodeText) ? DragDropEffects.Copy : DragDropEffects.None;
            e.Handled = true;
        };
        PreviewDrop += (_, e) =>
        {
            if (e.OriginalSource is DependencyObject d && FindTextBox(d) != null) return;
            e.Handled = TakeData(e.Data);
        };
        PreviewKeyDown += (_, e) =>
        {
            if (e.Key != Key.V || Keyboard.Modifiers != ModifierKeys.Control || Keyboard.FocusedElement is System.Windows.Controls.Primitives.TextBoxBase) return;
            if (CurrentPage is not (Page.Home or Page.Notes) || openNoteId != null) return;
            try { e.Handled = TakeData(Clipboard.GetDataObject()); } catch { }
        };
        SizeChanged += (_, _) => { if (IsLoaded && IsWide != wideLayout) Render(); };
        Render();
    }

    private static System.Windows.Controls.Primitives.TextBoxBase? FindTextBox(DependencyObject d)
    {
        for (DependencyObject? x = d; x != null; x = x is Visual or System.Windows.Media.Media3D.Visual3D ? VisualTreeHelper.GetParent(x) : LogicalTreeHelper.GetParent(x))
            if (x is System.Windows.Controls.Primitives.TextBoxBase t) return t;
        return null;
    }

    // ---------- frame ----------

    private UIElement CaptionButtons()
    {
        Border Button(string path, string tip, Brush hover, Brush hoverGlyph, Action onClick)
        {
            var glyph = new System.Windows.Shapes.Path
            {
                Data = Geometry.Parse(path), Stroke = C.Text, StrokeThickness = 1, Width = 10, Height = 10, SnapsToDevicePixels = true,
                HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
            };
            var b = new Border { Width = 46, Height = CaptionHeight, Background = Brushes.Transparent, Child = glyph, ToolTip = tip };
            WindowChrome.SetIsHitTestVisibleInChrome(b, true);
            b.MouseEnter += (_, _) => { b.Background = hover; glyph.Stroke = hoverGlyph; };
            b.MouseLeave += (_, _) => { b.Background = Brushes.Transparent; glyph.Stroke = C.Text; };
            b.MouseLeftButtonUp += (_, _) => onClick();
            return Ui.Keys(b, onClick, tip);
        }
        var row = Ui.Row(
            Button("M0,5.5 H10", "Minimize", C.Hover, C.Text, () => WindowState = WindowState.Minimized),
            Button("M0,0 L10,10 M10,0 L0,10", "Close", C.Hex("#C42B1C"), Brushes.White, Close));
        row.HorizontalAlignment = HorizontalAlignment.Right;
        row.VerticalAlignment = VerticalAlignment.Top;
        return row;
    }

    private UIElement Sidebar()
    {
        var logo = new Bars { Width = 34, Height = 34, BarBrush = C.Text, AccentBrush = Accent };
        var title = new TextBlock { Text = "Tokalot", FontFamily = C.Sans, FontWeight = FontWeights.Bold, FontSize = 23, Foreground = C.Text, Margin = new Thickness(8, 0, 0, 1), VerticalAlignment = VerticalAlignment.Center };
        var head = Ui.Row(logo, title);
        head.Margin = new Thickness(22, 26, 0, 4);

        var dismiss = new Border
        {
            Width = 22, Height = 22, CornerRadius = new CornerRadius(11), Background = Brushes.Transparent, Cursor = Cursors.Hand,
            Child = Icons.Get("close", 14, C.Sub), ToolTip = "Hide this tip",
        };
        var hint = Ui.Card(Ui.Stack(
            Spread(Ui.Text("Hold to talk", 13, C.Sub), dismiss),
            Ui.Row(KeyCap("Ctrl"), new TextBlock { Text = "+", FontSize = 14, Foreground = C.Sub, Margin = new Thickness(7, 0, 7, 0), VerticalAlignment = VerticalAlignment.Center }, KeyCap("Win")),
            Ui.Text("Tap once for hands-free. Esc cancels.", 12.5, C.Sub)), 16);
        ((StackPanel)hint.Child).Children[1].SetValue(MarginProperty, new Thickness(0, 8, 0, 8));
        hint.Margin = new Thickness(14, 0, 14, 18);
        hint.VerticalAlignment = VerticalAlignment.Bottom;
        if (S.HideShortcutTip) hint.Visibility = Visibility.Collapsed;
        dismiss.MouseEnter += (_, _) => dismiss.Background = C.Hover;
        dismiss.MouseLeave += (_, _) => dismiss.Background = Brushes.Transparent;
        void HideTip() { S.HideShortcutTip = true; S.Save(); hint.Visibility = Visibility.Collapsed; }
        dismiss.MouseLeftButtonUp += (_, _) => HideTip();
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
        static bool IsWords(Page p) => p is Page.Dictionary or Page.Style or Page.Snippets;
        void Item(Page p, string icon, string label, bool bottom = false)
        {
            var active = p == CurrentPage || (p == Page.Home && CurrentPage == Page.Stats) // word stats open from Home
                || (IsWords(p) && IsWords(CurrentPage));
            var row = Ui.Row(
                Spaced(Icons.Get(icon, 22, C.Text), 0, 0, 12, 0),
                Ui.Text(label, 15, C.Text, bold: active));
            var b = new Border
            {
                Child = row, CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 10, 14, 10), Margin = new Thickness(0, 0, 0, 4),
                Background = active ? C.NavActive : Brushes.Transparent, Cursor = Cursors.Hand,
            };
            b.MouseEnter += (_, _) => { if (!active) b.Background = C.Hover; };
            b.MouseLeave += (_, _) => { if (!active) b.Background = Brushes.Transparent; };
            b.MouseLeftButtonUp += (_, _) => Go(p);
            (bottom ? navBottom : nav).Children.Add(Ui.Keys(b, () => Go(p), label));
        }
        // One item per job, like the phone's tabs: Home, Notes (when on) and Words (Dictionary, Snippets and Style
        // together). Settings sits at the bottom.
        Item(Page.Home, "home", "Home");
        if (S.NotesBeta) Item(Page.Notes, "notes", "Notes");
        Item(wordsPage, "book", "Words");
        Item(Page.Settings, "settings", "Settings", bottom: true);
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
    internal double ExtentHeight => scroller.ExtentHeight;

    /**
     * Every text and key box holds a small scroll area of its own, and WPF lets it take the mouse wheel even
     * when it has nothing to scroll. So the page stopped while the pointer crossed one, which is most noticeable
     * over the stack of boxes in Settings › API keys. The wheel now goes to the page unless something under the
     * pointer can really scroll that way.
     */
    private void PassWheelToPage(object sender, MouseWheelEventArgs e)
    {
        ScrollViewer? inner = null;
        for (var d = e.OriginalSource as DependencyObject; d != null && d != scroller;
             d = d is Visual or System.Windows.Media.Media3D.Visual3D ? VisualTreeHelper.GetParent(d) : LogicalTreeHelper.GetParent(d))
        {
            if (d is not ScrollViewer sv) continue;
            var canScroll = e.Delta > 0 ? sv.VerticalOffset > 0 : sv.VerticalOffset < sv.ScrollableHeight;
            if (sv.ScrollableHeight > 0 && canScroll) return; // a box with more text than shows: let it scroll
            inner ??= sv;
        }
        if (inner == null) return; // nothing in the way: the page gets the wheel as usual
        e.Handled = true;
        scroller.RaiseEvent(new MouseWheelEventArgs(e.MouseDevice, e.Timestamp, e.Delta) { RoutedEvent = UIElement.MouseWheelEvent, Source = scroller });
    }

    internal void SetStyleTab(string id) => styleTab = id;

    internal void OpenSnippetEditor(Snippet? s) { editing = s; editingNew = s == null; Render(); }

    public void Go(Page p)
    {
        if (!S.WelcomeDone && WelcomeDue()) { S.WelcomeDone = true; S.Save(); } // clicked away from the welcome: it's skipped
        if (openNoteId != null) { NotePlayer.Stop(false); openNoteId = null; } // the sidebar's Notes goes back to the list too
        if (p != Page.Notes && p != Page.Home) CommitDelete();
        if (p != CurrentPage) scroller.ScrollToTop();
        CurrentPage = p;
        Render();
    }

    /** Rebuilds the current page, keeping the scroll position. */
    public void Render()
    {
        var offset = scroller.VerticalOffset;
        if (CurrentPage == Page.Notes && !S.NotesBeta) CurrentPage = Page.Home; // voice notes were switched off (or restored away)
        RenderNav();
        playerHost.Visibility = Visibility.Collapsed; // the note page puts it back
        var welcome = WelcomeDue();
        var col = new StackPanel { MaxWidth = !welcome && CurrentPage == Page.Settings ? 1100 : 760, Margin = new Thickness(36, 10, 36, 48) };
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
        scroller.ScrollToVerticalOffset(offset);
        NoteChip();
    }

    // ---------- two columns on wide windows ----------

    /** Marks the end of a page's full-width header (title and intro). */
    private sealed class HeaderEnd : FrameworkElement { }
    /** Marks where the second column starts; pages without one are balanced by section. */
    private sealed class ColBreak : FrameworkElement { }

    private const double ColumnGap = 32, WideAt = 1180;
    private bool wideLayout;
    /** Screenshot mode renders without a real window, so it sets the width here. */
    internal double? ForcedWidth { get; set; }
    private double ContentWidth => Math.Max(0, (ForcedWidth ?? ActualWidth / UiScale) - 232 - 72 - 20);
    private bool IsWide => ContentWidth >= WideAt;

    private static StackPanel StripMarkers(StackPanel col)
    {
        foreach (var m in col.Children.OfType<FrameworkElement>().Where(e => e is HeaderEnd or ColBreak).ToList()) col.Children.Remove(m);
        return col;
    }

    /** Rebuilds a one-column page as a header plus two columns. */
    private UIElement TwoColumns(StackPanel col)
    {
        var items = col.Children.Cast<UIElement>().ToList();
        col.Children.Clear();
        var root = new StackPanel { MaxWidth = 1500, Margin = col.Margin };

        int headerEnd = items.FindIndex(e => e is HeaderEnd);
        foreach (var e in items.Take(Math.Max(0, headerEnd))) root.Children.Add(e);
        var body = items.Skip(headerEnd + 1).ToList();
        // Home: the history's days are balanced over the two columns like settings sections.
        if (body.FindIndex(e => e is StackPanel { Tag: "history" }) is var hi and >= 0)
        {
            var h = (StackPanel)body[hi];
            var kids = h.Children.Cast<UIElement>().ToList();
            h.Children.Clear();
            body.RemoveAt(hi);
            body.InsertRange(hi, kids);
        }

        var left = new StackPanel();
        var right = new StackPanel();
        int brk = body.FindIndex(e => e is ColBreak);
        if (brk >= 0)
        {
            foreach (var e in body.Take(brk)) left.Children.Add(e);
            foreach (var e in body.Skip(brk + 1)) right.Children.Add(e);
        }
        else
        {
            // Settings: keep sections whole and in order, filling the left column to about half.
            var groups = new List<List<UIElement>>();
            foreach (var e in body)
            {
                if (groups.Count == 0 || (e is FrameworkElement fe && Equals(fe.Tag, "section"))) groups.Add(new List<UIElement>());
                groups[^1].Add(e);
            }
            double colW = (Math.Min(1500, ContentWidth) - ColumnGap) / 2;
            var heights = groups.Select(g => g.Sum(e => { e.Measure(new Size(colW, double.PositiveInfinity)); return e.DesiredSize.Height; })).ToList();
            double total = heights.Sum(), acc = 0;
            for (int i = 0; i < groups.Count; i++)
            {
                var target = acc + heights[i] / 2 <= total / 2 ? left : right;
                if (target == left) acc += heights[i];
                foreach (var e in groups[i]) target.Children.Add(e);
            }
        }
        // The first item of each column shouldn't carry a big top gap.
        foreach (var c in new[] { left, right })
            if (c.Children.Count > 0 && c.Children[0] is FrameworkElement f && f.Margin.Top > 8)
                f.Margin = new Thickness(f.Margin.Left, 4, f.Margin.Right, f.Margin.Bottom);

        var grid = new Grid();
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(ColumnGap) });
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.Children.Add(left);
        Grid.SetColumn(right, 2);
        grid.Children.Add(right);
        root.Children.Add(grid);
        return root;
    }

    private void Toast(string msg)
    {
        toastText.Text = msg;
        var a = new DoubleAnimationUsingKeyFrames();
        a.KeyFrames.Add(new LinearDoubleKeyFrame(1, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(120))));
        a.KeyFrames.Add(new LinearDoubleKeyFrame(1, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(1700))));
        a.KeyFrames.Add(new LinearDoubleKeyFrame(0, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(1950))));
        toast.BeginAnimation(OpacityProperty, a);
    }

    private static void Intro(StackPanel col, string title, string sub)
    {
        col.Children.Add(Ui.Heading(title));
        col.Children.Add(Spaced(Ui.Text(sub, 15, C.Sub), 0, 4, 0, 20));
        col.Children.Add(new HeaderEnd());
    }

    private static T Spaced<T>(T e, double l, double t, double r, double b) where T : FrameworkElement
    {
        e.Margin = new Thickness(l, t, r, b);
        return e;
    }

    private static void Open(string url)
    {
        try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); } catch { }
    }

    private static TextBlock Link(string text, Action onClick)
    {
        var t = Ui.Text(text, 14, C.Link);
        t.Cursor = Cursors.Hand;
        t.MouseLeftButtonUp += (_, _) => onClick();
        return Ui.Keys(t, onClick, text);
    }

    /** A row that stretches its first child and right-aligns the rest. */
    private static Grid Spread(UIElement left, params UIElement[] right)
    {
        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition());
        if (left is FrameworkElement lf) lf.VerticalAlignment = VerticalAlignment.Center;
        g.Children.Add(left);
        for (int i = 0; i < right.Length; i++)
        {
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            Grid.SetColumn(right[i], i + 1);
            if (right[i] is FrameworkElement fe) { fe.VerticalAlignment = VerticalAlignment.Center; fe.Margin = new Thickness(8, 0, 0, 0); }
            g.Children.Add(right[i]);
        }
        return g;
    }

    // ---------- Home ----------

    public static bool SetupComplete => S.CloudSttReady || ModelManager.IsReady;

    public void SetBannerProgress(int pct)
    {
        var line = $"Downloading Tokalot {App.Current.UpdateVersion}… {pct}%";
        if (bannerText != null) bannerText.Text = line;
        if (settingsUpdateText != null) settingsUpdateText.Text = line;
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

        if (App.InsideAnotherAppsStorage)
        {
            var c = Ui.Stack(
                Ui.Text("Tokalot is installed inside another app's private storage", 15.5, C.Warn, bold: true),
                Spaced(Ui.Text("That happens when the installer is opened from within another app instead of from your browser's downloads. Windows then hides Tokalot from the Start menu, doesn't start it when you sign in, and can show it an empty set of settings. To fix it, download the installer with your web browser and run it from File Explorer. Your settings and history are kept.", 14, C.Sub), 0, 4, 0, 12),
                Ui.Button("Download the installer", () => Open(Updater.SetupUrl), filled: true));
            col.Children.Add(Spaced(Ui.Card(c, 20), 0, 0, 0, 14));
        }

        if (!(app.Controller?.HotkeyWorks ?? true))
        {
            var c = Ui.Card(Ui.Text("Tokalot couldn't listen for Ctrl+Win. Quit it from the tray icon and open it again.", 15, C.Warn), 18);
            col.Children.Add(Spaced(c, 0, 0, 0, 14));
        }

        SpelledCard(col);

        WhatsNewCard(col);

        WaitingCards(col, home: true);

        VoiceCards(col);

        if (!SetupComplete)
        {
            var c = Ui.Stack(
                Ui.Heading("Finish setup", 30),
                Spaced(Ui.Text("Add a Groq API key (free) or download the offline model, and Ctrl+Win will start working in any app.", 15, C.Sub), 0, 6, 0, 14),
                Ui.Button("Open settings", () => OpenSettingsAt(SetupCategory), filled: true));
            col.Children.Add(Spaced(Ui.Card(c, 22), 0, 0, 0, 16));
        }

        // This month at a glance, once there's something to count.
        var wide = IsWide;
        if (History.All().Count > 0)
        {
        var m = Usage.This();
        FrameworkElement Stat(string value, string label)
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
        var pace = minutes > 0 ? Math.Round(spoken.Sum(e => TextTools.WordCount(e.Raw)) / minutes).ToString(CultureInfo.InvariantCulture) : "\u2013";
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
        sc.MouseLeftButtonUp += (_, _) => Go(Page.Stats);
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
        var q = search.Text.Trim();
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
                ? "Nothing yet. Click into any text box, hold Ctrl+Win and talk. Or drop a voice message, recording or WhatsApp chat on this window to get its text."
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

    private UIElement EntryView(Entry e)
    {
        var box = new StackPanel { Margin = new Thickness(22, 18, 22, 16) };
        var open = expanded.Contains(e.Id);
        if (open)
        {
            // Selectable when expanded.
            box.Children.Add(new TextBox
            {
                Text = e.Text, IsReadOnly = true, BorderThickness = new Thickness(0), Background = Brushes.Transparent,
                Foreground = C.Text, FontSize = 16.5, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap, Padding = new Thickness(-2, 0, 0, 0),
            });
        }
        else
        {
            var t = Ui.Text(e.Text, 16.5);
            t.MaxHeight = 16.5 * 1.4 * 6;
            t.TextTrimming = TextTrimming.CharacterEllipsis;
            t.Cursor = Cursors.Hand;
            t.MouseLeftButtonUp += (_, _) => { expanded.Add(e.Id); FillHistory(); };
            box.Children.Add(t);
            t.Focusable = false;
        }

        if (showOriginal.Contains(e.Id))
        {
            var orig = new Border
            {
                Background = C.Field, CornerRadius = new CornerRadius(14), Padding = new Thickness(14, 10, 14, 12), Margin = new Thickness(0, 12, 0, 0),
                Child = Ui.Stack(Ui.Text("ORIGINAL", 11, C.Sub, bold: true), new TextBox
                {
                    Text = e.Raw, IsReadOnly = true, BorderThickness = new Thickness(0), Background = Brushes.Transparent,
                    Foreground = C.Sub, FontSize = 14.5, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap, Padding = new Thickness(-2, 0, 0, 0),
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

        var actions = new List<UIElement> { Ui.Button("Copy", () => { _ = TextInjector.Copy(e.Text); Toast("Copied"); }, icon: "copy") };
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
        var row = Ui.Row(actions.ToArray());
        foreach (FrameworkElement a in row.Children) a.Margin = new Thickness(0, 0, 8, 0);

        var menu = new ContextMenu();
        // The button marks its click handled, so the menu has to open from the button's own action.
        Border more = null!;
        more = Ui.Button("", () => { menu.PlacementTarget = more; menu.IsOpen = true; }, icon: "more");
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
            var inNotes = Notes.Has(e.Id);
            var save = new MenuItem { Header = inNotes ? "Open in Notes" : "Save to Notes" };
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
    private UIElement SharedView(Note n, NoteImport.Info? info)
    {
        var box = new StackPanel { Margin = new Thickness(22, 18, 22, 16) };
        if (info?.Title is { } title)
        {
            var head = Ui.Text(title, 16.5, bold: true);
            head.TextTrimming = TextTrimming.CharacterEllipsis;
            box.Children.Add(Spaced(head, 0, 0, 0, 4));
        }
        var t = Ui.Text(n.Text.Trim(), 16.5);
        t.MaxHeight = 16.5 * 1.4 * 6;
        t.TextTrimming = TextTrimming.CharacterEllipsis;
        t.Cursor = Cursors.Hand;
        t.Focusable = false;
        t.MouseLeftButtonUp += (_, _) => OpenNote(n.Id);
        box.Children.Add(t);
        var voice = info?.Audio != null || info?.Duration > 0;
        var meta = DateTimeOffset.FromUnixTimeMilliseconds(n.Time).LocalDateTime.ToString("MMM d, h:mm tt", CultureInfo.InvariantCulture);
        meta += " · " + (voice ? "Shared voice message" : "Shared");
        if (info?.Source != null) meta += " from " + info.Source;
        if (info?.Duration > 0) meta += " · " + NoteMedia.Clock(info!.Duration);
        box.Children.Add(Spaced(Ui.Text(meta, 13.5, C.Sub), 0, 8, 0, 12));
        var open = Ui.Button("Open", () => OpenNote(n.Id), filled: true);
        var move = Ui.Button("Move to Notes", () => MoveToNotes(n.Id));
        var copy = Ui.Button("Copy", () => { _ = TextInjector.Copy(n.Text); Toast("Copied"); }, icon: "copy");
        var row = Ui.Row(open, move, copy);
        foreach (FrameworkElement a in row.Children) a.Margin = new Thickness(0, 0, 8, 0);
        var menu = new ContextMenu();
        Border more = null!;
        more = Ui.Button("", () => { menu.PlacementTarget = more; menu.IsOpen = true; }, icon: "more");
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

        FrameworkElement Stat(string value, string label) => Ui.Stack(Ui.Heading(value, 32), Ui.Text(label, 13, C.Sub));
        var cells = new[]
        {
            Stat(Ui.Compact(b.Words), "words"),
            Stat(Ui.Compact(b.Dictations), "dictations"),
            Stat(b.Dictations > 0 ? (b.Words / b.Dictations).ToString(CultureInfo.InvariantCulture) : "\u2013", "words each"),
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
        var rows = new List<UIElement>();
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
            $"Longest streak {Plural(b.Days.Best, "day")}" + (b.Days.Current > 1 ? $" \u00b7 {b.Days.Current} days running now" : ""));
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

        col.Children.Add(Spaced(Ui.Text(
            (b.Devices.Count > 1 ? "Words per month and clean-ups count every device that syncs. " : "") +
            (S.SyncFile.Length > 0 && S.SyncHistory ? "Pace, streaks and apps come from the dictation history, synced from your other devices too."
                : "Pace, streaks and apps come from this PC's history."), 13, C.Sub), 4, 8, 0, 0));
    }

    /** One row of a bar list: a label, a bar as long as [value] is next to [max], and the number. */
    private static UIElement StatBar(string label, long value, long max, string? sub = null)
    {
        var bar = new Grid { Height = 8, VerticalAlignment = VerticalAlignment.Center };
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Math.Max(value, 0), GridUnitType.Star) });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Math.Max(max - value, 0), GridUnitType.Star) });
        var track = new Border { Background = C.Field, CornerRadius = new CornerRadius(4) };
        Grid.SetColumnSpan(track, 2);
        bar.Children.Add(track);
        if (value > 0) bar.Children.Add(new Border { Background = C.Text, CornerRadius = new CornerRadius(4), MinWidth = 8 });
        var texts = Ui.Stack(Ui.Text(label, 15));
        if (sub != null) texts.Children.Add(Ui.Text(sub, 12.5, C.Sub));
        var g = new Grid { Margin = new Thickness(20, 12, 20, 12) };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(170) });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(64) });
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
        SpelledCard(col);
        var (box, input) = Ui.Field("", "Add words, separated by commas, e.g. Kubernetes, Nguyen, PostgreSQL", multiLine: true);
        col.Children.Add(box);
        var add = Ui.Button("Add", () =>
        {
            var existing = new HashSet<string>(S.Words.Select(w => w.ToLowerInvariant()));
            var fresh = input.Text.Split(new[] { ',', '\n', '\r' }).Select(w => w.Trim())
                .Where(w => w.Length > 0 && existing.Add(w.ToLowerInvariant())).ToList();
            if (fresh.Count > 0)
            {
                S.Words.AddRange(fresh);
                S.Save();
                Render();
                Toast($"Added {fresh.Count} {(fresh.Count == 1 ? "word" : "words")}");
            }
            else if (input.Text.Trim().Length > 0) Toast("Already in your dictionary");
        }, filled: true);
        add.HorizontalAlignment = HorizontalAlignment.Right;
        col.Children.Add(Spaced(add, 0, 10, 0, 16));

        col.Children.Add(Spaced(Ui.List(Ui.SettingRow("Learn from my corrections",
            "After Tokalot pastes a dictation, it looks at that text box again for up to two minutes. " +
            "If you respell one word into a name or a term (Kaitlin to Caitlyn, get hub to GitHub), the new spelling is added here, " +
            "and a note lets you undo it. A word you spell out while dictating (K-U-B-O-T-A) is added too. Ordinary words are left alone. The text is only compared on this PC, never saved or sent; " +
            "the learned word is all that's kept. Works in most apps, but not ones that don't let other programs read their text boxes.",
            Ui.Switch(S.LearnWords, v => { S.LearnWords = v; S.Save(); }))), 0, 0, 0, 16));

        col.Children.Add(new ColBreak());
        if (S.Words.Count == 0)
        {
            col.Children.Add(Ui.Card(Ui.Text("No words yet.", 16, C.Sub), 22));
            return;
        }
        var rows = S.Words.OrderBy(w => w, StringComparer.OrdinalIgnoreCase).Select(w =>
        {
            var remove = Ui.Button("", () => { S.Words.Remove(w); S.LearnedWords.Remove(w); S.Save(); Render(); }, icon: "close");
            remove.BorderThickness = new Thickness(0);
            remove.Background = Brushes.Transparent;
            var name = S.LearnedWords.Contains(w)
                ? (UIElement)Ui.Row(Ui.Text(w, 16), Spaced(Ui.Text("learned", 12.5, C.Sub), 10, 2, 0, 0))
                : Ui.Text(w, 16);
            return (UIElement)Spaced(Spread(name, remove), 20, 8, 12, 8);
        }).ToArray();
        col.Children.Add(Ui.List(rows));
    }

    /**
     * Words the user spelled out letter by letter while dictating (see Learn.Spelled), offered for the dictionary.
     * Shown on Home and Dictionary until each is added or turned down.
     */
    private void SpelledCard(StackPanel col)
    {
        var words = S.SuggestedWords.Where(w => !S.Words.Contains(w, StringComparer.OrdinalIgnoreCase)).ToList();
        if (words.Count == 0) return;
        var rows = new List<UIElement>
        {
            Spaced(Ui.Stack(
                Ui.Text(words.Count == 1 ? "You spelled out a word" : $"You spelled out {words.Count} words", 15.5, bold: true),
                Ui.Text(words.Count == 1
                    ? "Add it to your dictionary so it's spelled right without spelling it next time."
                    : "Add them to your dictionary so they're spelled right without spelling them next time.", 13.5, C.Sub)), 20, 14, 18, 14),
        };
        foreach (var w in words)
        {
            var notNow = Ui.Button("Not now", () =>
            {
                S.SuggestedWords.Remove(w);
                if (!S.DismissedWords.Contains(w, StringComparer.OrdinalIgnoreCase)) S.DismissedWords.Add(w);
                S.Save();
                Render();
            });
            var add = Ui.Button("Add", () =>
            {
                S.SuggestedWords.Remove(w);
                if (!S.Words.Contains(w, StringComparer.OrdinalIgnoreCase)) S.Words.Add(w);
                S.Save();
                Render();
                Toast($"Added “{w}” to your dictionary");
            }, filled: true);
            rows.Add(Spaced(Spread(Ui.Text(w, 16), notNow, add), 20, 10, 16, 10));
        }
        col.Children.Add(Spaced(Ui.List(rows.ToArray()), 0, 0, 0, 16));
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
                var choose = Ui.Button("Choose how…", () => ImportPopup(wid), filled: true);
                choose.Margin = new Thickness(0, 0, 8, 0);
                col.Children.Add(Spaced(Ui.Card(Ui.Stack(
                    Ui.Text("Transcribe " + (w.Name.Length > 0 ? w.Name : "this recording") + "?", 15.5, bold: true),
                    Spaced(Ui.Text($"About {NoteImport.Hours(w.Duration)} of audio.", 13.5, C.Sub), 0, 2, 0, 10),
                    Ui.Row(choose, Ui.Button("Remove", () => { if (Ui.Dialog(this, "Remove this recording? It can't be brought back.", "Remove")) { NoteImport.DeleteMedia(wid); Render(); } }))), 20), 0, 0, 0, 16));
                AutoPopup(w.Id);
                continue;
            }
            var running = NoteImport.IsRunning(w.Id);
            var status = running ? (w.Progress.Length > 0 ? "Transcribing " + w.Progress + "…" : w.ChatFile != null ? "Reading the chat…" : "Transcribing…")
                : w.Status == "pending" ? "Tokalot closed before this was transcribed."
                : "Couldn't transcribe it: " + NoteImport.PlainError(w.Error);
            var actions = new List<UIElement>();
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
            }
            if (!running)
                actions.Add(Ui.Button("Remove", () =>
                {
                    if (!Ui.Dialog(this, w.ChatFile != null ? "Remove this chat? It can't be brought back." : "Remove this recording? It can't be brought back.", "Remove")) return;
                    NoteImport.DeleteMedia(w.Id);
                    Render();
                }));
            col.Children.Add(Spaced(Ui.Card(Ui.Stack(
                Ui.Text(w.Name.Length > 0 ? w.Name : w.ChatFile != null ? "WhatsApp chat" : "Recording", 15.5, bold: true),
                Spaced(Ui.Text(status, 13.5, running ? C.Sub : C.Amber), 0, 2, 0, actions.Count > 0 ? 10 : 0),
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
            var parts = new List<UIElement>
            {
                Ui.Text(name, 15.5, bold: true),
                Spaced(Ui.Text(state, 13.5, failed ? C.Amber : C.Sub), 0, 2, 0, 0),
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
                foreach (var (v, label) in new (string?, string)[] { (null, $"Settings ({settingsName})"), ("GROQ", "Groq"), ("OPENAI", "OpenAI"), ("local", "This computer") })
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
            var buttons = new List<UIElement>();
            void Add(string label, Action a, bool filled = false) => buttons.Add(Ui.Button(label, () => { a(); Render(); }, filled: filled));
            if (chat)
            {
                if (j.VoiceState == "run") Add("Pause", () => NoteImport.PauseVoice(j.Id));
                else if (j.VoiceState == "paused") Add("Resume", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                else if (j.VoiceState == "failed") Add("Try again", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                else if (j.VoiceState == "ask") { var aid = j.Id; Add("Choose how…", () => ImportPopup(aid), filled: true); }
                else if (left > 0) Add("Finish the rest", () => NoteImport.ChooseVoice(S, j.Id, true), filled: true);
                if (left > 0 && j.VoiceState is "run" or "paused" or "failed" or "ask") Add("Leave the rest out", () => NoteImport.ChooseVoice(S, j.Id, false));
            }
            else if (j.Status == "ask") { var rid = j.Id; Add("Choose how…", () => ImportPopup(rid), filled: true); }
            else if (j.Status == "failed") Add("Try again", () => _ = NoteImport.Transcribe(S, j.Id), filled: true);
            if (j.VoiceState == "failed") Add("On this computer", () => NoteImport.ChooseVoice(S, j.Id, true, "local"));
            else if (!chat && j.Status == "failed") Add("On this computer", () => { NoteImport.SetVia(S, j.Id, "local"); _ = NoteImport.Transcribe(S, j.Id); });
            if (Notes.Has(j.Id)) buttons.Add(Ui.Button("Open note", () => { Go(Page.Notes); OpenNote(j.Id); }));
            if (buttons.Count > 0) parts.Add(Spaced(Wrap(buttons), 0, 10, 0, 0));
            col.Children.Add(Spaced(Ui.Card(Ui.Stack(parts.ToArray()), 20), 0, 0, 0, 12));
        }
    }

    /**
     * WhatsApp chats whose voice messages need something: a big one (over 2 hours of audio) asks first, with what it
     * would take on the person's keys; one being transcribed shows how far it got and any pause; one that stopped says why.
     */
    /** Imports whose pop-up already opened by itself, so it opens once; "Choose how…" opens it again. */
    private readonly HashSet<long> importPopupShown = new();

    /**
     * The pop-up before a big import (over 10 minutes of audio, a chat or one recording): every way to do it with its
     * cost and time, starting on the last pick. A paid way above the limit on the Imports page asks once more.
     * Same choices as Android's importPopup.
     */
    private void ImportPopup(long id)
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
                GroupName = "way" + id, IsChecked = w.Via == picked, Margin = new Thickness(0, 5, 0, 5), VerticalContentAlignment = VerticalAlignment.Top,
                Content = Ui.Stack(Ui.Text(w.Title + (price.Length > 0 ? "  ·  " + price : ""), 14.5, bold: true), Ui.Text(w.Detail, 12.5, C.Sub)),
            };
            var via = w.Via;
            rb.Checked += (_, _) => picked = via;
            panel.Children.Add(rb);
        }
        var summary = chat ? $"{i.VoiceCount:N0} voice messages, about {NoteImport.Hours(secs)} of audio · {i.Name}" : $"About {NoteImport.Hours(secs)} of audio · {i.Name}";
        if (!Ui.Dialog(this, summary, "Start", "Later", chat ? "Transcribe the voice messages?" : "Transcribe this recording?", extra: panel)) return;
        if (picked == "keys") { OpenSettingsAt(KeysPage); return; }
        var way = ways.First(w => w.Via == picked);
        if (NoteImport.OverCap(S, way) && !Ui.Dialog(this,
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
        Dispatcher.BeginInvoke(() => ImportPopup(id));
    }

    private void VoiceCards(StackPanel col)
    {
        foreach (var j in NoteImport.VoiceJobs())
        {
            var buttons = new List<UIElement>();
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
                Add("Choose how…", () => ImportPopup(id), filled: true);
                Add("Leave them out", () => NoteImport.ChooseVoice(S, j.Id, false));
                AutoPopup(j.Id);
            }
            else if (j.VoiceState == "failed")
            {
                head = j.Name;
                body = NoteImport.VoiceStatus(j) + ". Stopped: " + (j.Error.Length > 0 ? j.Error : "unknown error");
                color = C.Amber;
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
    private static WrapPanel Wrap(List<UIElement> buttons)
    {
        var w = new WrapPanel();
        foreach (var b in buttons) { if (b is FrameworkElement fe) fe.Margin = new Thickness(0, 0, 8, 6); w.Children.Add(b); }
        return w;
    }

    // ---------- Notes (beta) ----------

    private void BuildNotes(StackPanel col)
    {
        if (openNoteId is { } open) { BuildNote(col, open); return; }
        Intro(col, "Notes", "Dictate without a text box: hold Ctrl+Shift+Win, or pick New voice note in the tray menu. Each dictation is saved here as its own note and copied to the clipboard. You can also add a recording, like a WhatsApp voice message saved to this PC, and it's transcribed into a note. A chat exported from WhatsApp goes on Home with its voice messages transcribed.");
        col.Children.Add(Spaced(Ui.Button("Add a recording or chat", AddRecording, filled: true), 0, 0, 0, 16));
        if (!S.NotesFeedbackDone)
        {
            // The beta asks whether it's worth keeping: a short public form on GitHub, nothing sent from here.
            void Done() { S.NotesFeedbackDone = true; S.Save(); Render(); }
            var useful = Ui.Button("Useful", () => { Open(NotesFeedbackUrl("useful")); Done(); }, filled: true);
            useful.Margin = new Thickness(0, 0, 8, 0);
            var close = CloseX(Done, "Close");
            close.VerticalAlignment = VerticalAlignment.Top;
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
            col.Children.Add(Ui.Card(Ui.Text("No notes yet. Press Ctrl+Shift+Win, or New voice note in the tray menu, and talk.", 16, C.Sub), 24));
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
        b.MouseEnter += (_, _) => b.Opacity = 0.82;
        b.MouseLeave += (_, _) => b.Opacity = 1;
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; onClick(); };
        return Ui.Keys(b, onClick, label);
    }

    /** "All" and a chip per tag, a chip for the dates when a range is on, and the sort menu (with the dates) at the end. */
    private FrameworkElement NotesFilterRow(List<string> tags)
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
        var menu = new ContextMenu();
        foreach (var o in Enum.GetValues<NoteFind.Sort>())
        {
            var item = new MenuItem { Header = NoteFind.Label(o), IsCheckable = true, IsChecked = notesFilter.Order == o };
            item.Click += (_, _) => { notesFilter = notesFilter with { Order = o }; Render(); };
            menu.Items.Add(item);
        }
        menu.Items.Add(new Separator());
        var dates = new MenuItem { Header = "Show dates" };
        foreach (var (label, from, to) in DateRanges())
        {
            var item = new MenuItem { Header = label, IsCheckable = true, IsChecked = notesFilter.From == from && notesFilter.To == to };
            item.Click += (_, _) => { notesFilter = notesFilter with { From = from, To = to }; Render(); };
            dates.Items.Add(item);
        }
        var pick = new MenuItem { Header = "Pick a day…" };
        pick.Click += (_, _) => PickDay();
        dates.Items.Add(pick);
        menu.Items.Add(dates);
        Border sort = null!;
        sort = TagChip(NoteFind.Label(notesFilter.Order).Replace(" first", "") + " ▾", () => { menu.PlacementTarget = sort; menu.IsOpen = true; });
        sort.ContextMenu = menu;
        System.Windows.Automation.AutomationProperties.SetName(sort, "Sort: " + NoteFind.Label(notesFilter.Order));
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

    private void PickDay()
    {
        var cal = new System.Windows.Controls.Calendar { SelectionMode = CalendarSelectionMode.SingleDate, DisplayDateEnd = DateTime.Today, Margin = new Thickness(0, 4, 0, 0) };
        if (!Ui.Dialog(this, "", "Show", title: "Show notes from", extra: cal) || cal.SelectedDate is not { } day) return;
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
    private void EditTags(long id)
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
            if (Notes.CleanTags(new[] { input.Text }).FirstOrDefault() is not { } t) return;
            var same = known.FirstOrDefault(k => string.Equals(k, t, StringComparison.OrdinalIgnoreCase));
            if (same == null) { known.Add(t); known = Notes.CleanTags(known); same = t; }
            picked.Add(same);
            input.Text = "";
            Fill();
        }
        input.PreviewKeyDown += (_, e) => { if (e.Key == Key.Enter) { e.Handled = true; AddTyped(); } };
        var add = Ui.Button("Add", AddTyped);
        add.Margin = new Thickness(8, 0, 0, 0);
        var line = new Grid { Margin = new Thickness(0, 10, 0, 0) };
        line.ColumnDefinitions.Add(new ColumnDefinition());
        line.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        line.Children.Add(box);
        Grid.SetColumn(add, 1);
        line.Children.Add(add);
        var body = Ui.Stack(chips, line);
        if (known.Count == 0) body.Children.Insert(0, Ui.Text("No tags yet. Type one below.", 14, C.Sub));
        if (!Ui.Dialog(this, "", "Save", title: "Tags", extra: body)) return;
        AddTyped(); // typed but not added yet: meant to be
        var tags = Notes.CleanTags(picked);
        if (!tags.SequenceEqual(Notes.CleanTags(mine)))
            try { Notes.SetTags(id, tags); } catch { Toast("Couldn't save the tags"); }
        Render();
    }

    /** The highlight for searched-for words: the accent, see-through. */
    private static Brush HitBrush
    {
        get
        {
            var c = Accent is SolidColorBrush b ? b.Color : Color.FromRgb(0x6E, 0xA8, 0xFE);
            return new SolidColorBrush(Color.FromArgb(0x50, c.R, c.G, c.B));
        }
    }

    /** [s] in a TextBlock, with the words searched for marked. */
    private static TextBlock Marked(string s, double size, Brush? color, bool bold, List<string> words)
    {
        var t = Ui.Text("", size, color, bold);
        foreach (var (text, hit) in NoteFind.Pieces(s, words))
            t.Inlines.Add(new System.Windows.Documents.Run(text) { Background = hit ? HitBrush : null, FontWeight = hit ? FontWeights.SemiBold : t.FontWeight });
        return t;
    }

    /** A small round ✕. */
    private static Border CloseX(Action onClick, string tip)
    {
        var x = new Border
        {
            Width = 26, Height = 26, CornerRadius = new CornerRadius(13), Background = Brushes.Transparent, Cursor = Cursors.Hand,
            Child = Icons.Get("close", 15, C.Sub), ToolTip = tip,
        };
        x.MouseEnter += (_, _) => x.Background = C.Hover;
        x.MouseLeave += (_, _) => x.Background = Brushes.Transparent;
        x.MouseLeftButtonUp += (_, e) => { e.Handled = true; onClick(); };
        return Ui.Keys(x, onClick, tip);
    }

    private void AddRecording()
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "Add a recording or chat", Multiselect = true,
            Filter = "Recordings and WhatsApp chats|" + string.Join(";", NoteImport.Extensions.Concat(new[] { ".zip", ".txt" }).Select(e => "*" + e)) +
                "|All files|*.*",
        };
        if (dlg.ShowDialog(this) != true) return;
        AddFiles(dlg.FileNames, home: false);
    }

    /**
     * Files added, dropped or pasted in: a WhatsApp chat export (.zip or .txt) becomes a note on Home, a recording is
     * transcribed. [home]: dropped or pasted, so recordings go on Home too, like something shared in on the phone.
     */
    private void AddFiles(IReadOnlyCollection<string> files, bool home)
    {
        var chats = 0;
        var added = files.Count(f =>
        {
            if (WhatsAppChat.IsChatFile(f)) { var ok = NoteImport.AddChat(S, f); if (ok) chats++; return ok; }
            return NoteImport.Extensions.Contains(System.IO.Path.GetExtension(f).ToLowerInvariant()) && NoteImport.AddRecording(S, f, home);
        });
        if (added < files.Count) Toast(added == 0 ? "Tokalot can't read that file" : "Some files couldn't be read");
        else if (chats > 0 && CurrentPage != Page.Home) Toast("The chat is on Home");
        Render();
    }

    /** Text dropped or pasted in: a note on Home. */
    private void AddDroppedText(string text)
    {
        if (NoteImport.AddText(text) == null) return;
        if (CurrentPage != Page.Home) Toast("Added to Home");
        Render();
    }

    /** Ctrl+V outside a text box, or a drop on the window: files (a chat export, a voice message) or text, such as a copied message. */
    private bool TakeData(IDataObject data)
    {
        if (data.GetDataPresent(DataFormats.FileDrop) && data.GetData(DataFormats.FileDrop) is string[] { Length: > 0 } files)
        {
            AddFiles(files, home: true);
            return true;
        }
        if (data.GetDataPresent(DataFormats.UnicodeText) && data.GetData(DataFormats.UnicodeText) is string { Length: > 0 } text && text.Trim().Length > 0)
        {
            AddDroppedText(text);
            return true;
        }
        return false;
    }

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

    /**
     * The beta's feedback form on GitHub (.github/ISSUE_TEMPLATE/voice-notes-feedback.yml), with the vote in the
     * title and the app and Windows version filled in. Nothing else about the PC or the notes is sent.
     */
    private static string NotesFeedbackUrl(string vote) =>
        Updater.RepoUrl + "/issues/new?template=voice-notes-feedback.yml&title=" + Uri.EscapeDataString("[Voice notes] " + vote) +
        "&app=" + Uri.EscapeDataString($"Tokalot {Updater.CurrentVersion} on Windows {Environment.OSVersion.Version}");

    /**
     * A note in the list: its title and first line (or, while searching, the bit that matched, words marked), its tags,
     * and when it was made ([withDate]: the day too, when the list isn't split into days). Clicking it opens the note.
     */
    /**
     * One note in the list: its name as the heading (its title, or its first line when it has none) with the time at the
     * end, and one quiet line under it (voice note and length, where it came from, tags). While searching, the bit that
     * matched shows under the name too.
     */
    private UIElement NoteRow(NoteFind.Item n, NoteImport.Info? info, List<string> words, bool withDate)
    {
        var voice = info?.Audio != null;
        var snip = words.Count > 0 ? NoteFind.Snippet(n.Text, words) : null;
        var name = Marked(NoteName(n.Title, n.Text), 16, null, n.Title != null, words);
        name.TextWrapping = TextWrapping.NoWrap; name.TextTrimming = TextTrimming.CharacterEllipsis;
        var time = Ui.Text(DateTimeOffset.FromUnixTimeMilliseconds(n.Time).LocalDateTime.ToString(withDate ? "MMM d" : "h:mm tt", CultureInfo.InvariantCulture), 13, C.Sub);
        time.Margin = new Thickness(12, 0, 0, 0);
        time.VerticalAlignment = VerticalAlignment.Center;
        var stack = Ui.Stack(Spread(name, time));
        if (snip != null)
        {
            var found = Marked(snip, 14, C.Sub, false, words);
            found.MaxHeight = 14 * 1.4 * 2;
            found.TextTrimming = TextTrimming.CharacterEllipsis;
            stack.Children.Add(Spaced(found, 0, 2, 0, 0));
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
            meta.TextTrimming = TextTrimming.CharacterEllipsis;
            metaRow.Children.Add(meta);
            stack.Children.Add(Spaced(metaRow, 0, 3, 0, 0));
        }
        var row = new Border
        {
            Padding = new Thickness(16, 10, 16, 10), Margin = new Thickness(6, 3, 6, 3), CornerRadius = new CornerRadius(18),
            Background = Brushes.Transparent, Cursor = Cursors.Hand, Child = stack,
        };
        row.MouseEnter += (_, _) => row.Background = C.Hover;
        row.MouseLeave += (_, _) => row.Background = Brushes.Transparent;
        var find = notesFilter.Query;
        row.MouseLeftButtonUp += (_, _) => OpenNote(n.Id, find);
        // Untitled notes get a title from the AI in the background, a few at a time, so the list reads as names. Only with
        // AI cleanup on (the notes' words already go to it); each note is asked once per window.
        if (n.Title == null && info?.TitleOff != true && n.Text.Trim().Length >= 40 && S.Cleanup != "OFF" && listTitling < 3 && titleTried.Add(n.Id))
            ListTitle(n.Id, n.Text);
        return Ui.Keys(row, () => OpenNote(n.Id, find), NoteName(n.Title, n.Text));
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
    private readonly List<System.Windows.Documents.Run> noteRuns = new();
    private int noteLit = -1;
    private TextBlock? noteText;
    private Slider? noteSlider;
    private TextBlock? noteElapsed, noteRemain;
    private bool noteSliderSetting;
    /** The "Click any word" hint, hidden at once when it's used. */
    private FrameworkElement? noteHint;
    /** The timeline's points as shown, so playback can mark the one being played. */
    private readonly List<(double Time, TextBlock Text, Border Bar)> notePoints = new();
    private int noteNow = -1;
    /** Notes asked for a title in this window already, so a failure isn't retried on every redraw. */
    private readonly HashSet<long> titleTried = new();

    /** The accent for marks on the page; the white accent would vanish on a light page, so it's the text colour there. */
    private static Brush Accent => !C.Dark && S.Accent == 0xFFFFFFFF ? C.Text : C.Argb(S.Accent);

    /** The words of the search a note was opened from, marked on its page. */
    private string noteFind = "";

    private void OpenNote(long id, string find = "")
    {
        openNoteId = id;
        noteFind = find;
        noteSummaryShown = noteTimelineShown = false;
        noteSilence = null;
        noteResumeAt = 0;
        noteFollow = true;
        NotePlayer.Stop(false);
        scroller.ScrollToTop();
        Render();
    }

    private void CloseNote()
    {
        NotePlayer.Stop(false);
        noteTimer.Stop();
        openNoteId = null;
        Render();
    }

    /**
     * The note page, laid out like the phone's: the title, then Summary and Timeline as small buttons that open
     * below them, then the text (a voice note's words can be clicked to play from there), the rest in the ⋮ menu,
     * and a slim player along the bottom of the window.
     */
    private void BuildNote(StackPanel col, long id)
    {
        var back = Ui.Button(CurrentPage == Page.Home ? "Home" : "Notes", CloseNote, icon: "back");
        var note = Notes.All().FirstOrDefault(x => x.Id == id && x.Id != pendingDelete);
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
                    Dispatcher.BeginInvoke(() => { if (openNoteId == id) { noteSilence = found; NoteRecut(); } });
                });
            }
        }
        NoteRecut();
        // A note with no title gets one from the AI in the background; without a key or on a failure it just stays without.
        if (info?.Title == null && info?.TitleOff != true && note.Text.Trim().Length >= 40 && titleTried.Add(id)) MakeTitle(note);

        // The ⋮ menu: what's set once and left alone, and the rarer actions.
        var menu = new ContextMenu();
        Border more = null!;
        more = Ui.Button("", () => { menu.PlacementTarget = more; menu.IsOpen = true; }, icon: "more");
        if (voice)
        {
            // Only this note changes; the default for every note is in Settings › Notes.
            var silence = new MenuItem { Header = "Skip silence (this note)", IsCheckable = true, IsChecked = NoteSkipSilence(id) };
            silence.Click += (_, _) => NoteSetForThis(id, "skipSilence", !NoteSkipSilence(id), S.NoteSkipSilence);
            var ums = new MenuItem { Header = "Skip ums (this note)", IsCheckable = true, IsChecked = NoteSkipUms(id) };
            ums.Click += (_, _) => NoteSetForThis(id, "skipUms", !NoteSkipUms(id), S.NoteSkipUms);
            menu.Items.Add(silence);
            menu.Items.Add(ums);
            NoteSpeedItems(menu);
        }
        var tagsItem = new MenuItem { Header = "Tags…" };
        tagsItem.Click += (_, _) => EditTags(id);
        menu.Items.Add(tagsItem);
        var rename = new MenuItem { Header = "Rename" };
        rename.Click += (_, _) =>
        {
            // Saving it empty removes the title, and the AI doesn't make another for this note.
            if (Ui.Prompt(this, "Rename", "Leave it empty for no title.", NoteImport.Get(id)?.Title ?? "") is not { } named) return;
            NoteImport.SetTitle(id, named);
            Render();
        };
        menu.Items.Add(rename);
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

        if (info?.Title is { } title) col.Children.Add(Spaced(Ui.Heading(title, 30), 4, 16, 0, 0));
        var stamp = DateTimeOffset.FromUnixTimeMilliseconds(note.Time).LocalDateTime.ToString("dddd, MMM d · h:mm tt", CultureInfo.InvariantCulture);
        if (info?.Source != null) stamp += " · from " + info.Source;
        col.Children.Add(Spaced(Ui.Text(stamp, 13.5, C.Sub), 4, info?.Title != null ? 4 : 16, 0, 10));
        // Its tags: click one for every note with it, "+ Tag" to add or remove some.
        var tagRow = new WrapPanel { Margin = new Thickness(0, 0, 0, 8) };
        foreach (var t in note.Tags ?? new()) tagRow.Children.Add(TagChip(t, () => ShowTag(t)));
        tagRow.Children.Add(TagChip("+ Tag", () => EditTags(id), quiet: true));
        col.Children.Add(tagRow);

        // Summary and Timeline: small buttons above the text, each opening right under them. They're reached for
        // instead of reading, so they come first and the text follows.
        var segments = info?.Segments ?? new();
        var buttons = Ui.Row(NotePill("≡", "Summary", noteSummaryShown, () =>
        {
            noteSummaryShown = !noteSummaryShown;
            if (noteSummaryShown && NoteImport.Get(id)?.Summary(S.NoteSummaryLevel) == null) Summarize(note, S.NoteSummaryLevel, voice, false);
            else Render();
        }));
        if (voice && segments.Count >= 2)
        {
            var timeline = NotePill("⏱", "Timeline", noteTimelineShown, () =>
            {
                noteTimelineShown = !noteTimelineShown;
                if (noteTimelineShown && NoteImport.Get(id)?.Index == null) RunNote(id, "Making the timeline…", () => NoteImport.MakeIndex(S, id, segments));
                else Render();
            });
            timeline.Margin = new Thickness(8, 0, 0, 0);
            buttons.Children.Add(timeline);
        }
        // The whole text in one click (a summary has its own copy button on its panel).
        var copyPill = NotePill("⧉", "Copy text", false, () => { _ = TextInjector.Copy(note.Text); Toast("Copied"); });
        copyPill.Margin = new Thickness(8, 0, 0, 0);
        buttons.Children.Add(copyPill);
        col.Children.Add(Spaced(buttons, 0, 0, 0, 14));

        noteBusy.TryGetValue(id, out var busy);
        notePoints.Clear();
        noteNow = -1;
        if (noteError.TryGetValue(id, out var err)) col.Children.Add(Spaced(Ui.Text("Couldn't do that: " + err, 14, C.Amber), 4, 0, 0, 12));
        if (noteSummaryShown) col.Children.Add(Spaced(SummaryPanel(note, info, voice, busy), 0, 0, 0, 14));
        if (noteTimelineShown && voice) col.Children.Add(Spaced(TimelinePanel(id, info, segments, busy), 0, 0, 0, 14));

        // The text. A voice note's is built word by word so a click plays from that word and playback lights it up.
        FrameworkElement body;
        // Opened from a search: the words searched for are marked, and Play starts at the first of them.
        var findWords = NoteFind.Words(noteFind);
        int? firstHit = null;
        noteRuns.Clear();
        noteLit = -1;
        noteText = null;
        noteHint = null;
        if (voice)
        {
            var t = noteText = new TextBlock { FontSize = 16.5, FontFamily = C.Sans, Foreground = C.Text, TextWrapping = TextWrapping.Wrap, LineHeight = 16.5 * 1.5 };
            // Screen readers get the text as one block; the words are only for the mouse and stay out of the Tab order.
            System.Windows.Automation.AutomationProperties.SetName(t, note.Text);
            for (var i = 0; i < noteWords.Count; i++)
            {
                if (i > 0) t.Inlines.Add(new System.Windows.Documents.Run(noteWords[i].Start - noteWords[i - 1].End >= 2.0 ? "\n\n" : " "));
                var run = new System.Windows.Documents.Run(noteWords[i].Text) { Cursor = Cursors.Hand, Focusable = false };
                if (findWords.Count > 0 && findWords.Any(w => noteWords[i].Text.Contains(w, StringComparison.OrdinalIgnoreCase)))
                {
                    run.Background = HitBrush;
                    run.FontWeight = FontWeights.SemiBold;
                    firstHit ??= i;
                }
                var at = noteWords[i].Start;
                run.MouseLeftButtonUp += (_, e) => { e.Handled = true; NoteHintSeen(); NotePlay(at); };
                t.Inlines.Add(run);
                noteRuns.Add(run);
            }
            body = t;
            if (!S.NoteWordHintSeen)
                col.Children.Add(noteHint = Spaced(Spread(Ui.Text("Click any word to play from there", 13.5, C.Sub), CloseX(NoteHintSeen, "Hide this tip")), 4, 0, 0, 8));
        }
        else if (findWords.Count > 0) body = Marked(note.Text, 16.5, null, false, findWords);
        else body = new TextBox
        {
            Text = note.Text, IsReadOnly = true, BorderThickness = new Thickness(0), Background = Brushes.Transparent,
            Foreground = C.Text, FontSize = 16.5, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap, Padding = new Thickness(-2, 0, 0, 0),
            VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
        };
        col.Children.Add(Ui.Card(body, 24));

        if (voice && firstHit is { } jump && NotePlayer.File != noteFile && noteResumeAt == 0)
        {
            noteResumeAt = noteWords[jump].Start;
            var run = noteRuns[jump];
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () => run.BringIntoView());
        }
        if (voice) { playerHost.Child = NotePlayerBar(); playerHost.Visibility = Visibility.Visible; }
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

    private async void MakeTitle(Note n)
    {
        if (await NoteImport.MakeTitle(S, n.Id, n.Text) != null && CurrentPage is Page.Notes or Page.Home) Render();
    }

    /** The word hint goes for good once a word is clicked or it's closed. */
    private void NoteHintSeen()
    {
        if (noteHint != null) noteHint.Visibility = Visibility.Collapsed;
        if (S.NoteWordHintSeen) return;
        S.NoteWordHintSeen = true;
        S.Save();
    }

    /** Summary and Timeline: quiet outlined pills with a small glyph, filled while their card is open. */
    private static Border NotePill(string glyph, string label, bool open, Action onClick)
    {
        var fg = open ? C.Card : C.Text;
        var b = Ui.Stadium(new Border
        {
            Background = open ? C.Text : Brushes.Transparent, BorderBrush = open ? C.Text : C.Pill, BorderThickness = new Thickness(1),
            Padding = new Thickness(12, 0, 14, 0), MinHeight = 32, Cursor = Cursors.Hand, HorizontalAlignment = HorizontalAlignment.Left,
            Child = Ui.Row(Spaced(Ui.Text(glyph, 13, fg), 0, 0, 6, 0), Ui.Text(label, 13.5, fg)),
        });
        b.MouseEnter += (_, _) => b.Opacity = 0.82;
        b.MouseLeave += (_, _) => b.Opacity = 1;
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; onClick(); };
        return Ui.Keys(b, onClick, label);
    }

    /** Three grey bars that pulse gently while a summary or the timeline is being made. */
    private static FrameworkElement Skeleton(string what)
    {
        var box = new StackPanel { Margin = new Thickness(0, 4, 0, 0) };
        foreach (var w in new[] { 1.0, 0.8, 0.55 })
        {
            var g = new Grid { Margin = new Thickness(0, 0, 0, 10) };
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(w, GridUnitType.Star) });
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1 - w, GridUnitType.Star) });
            g.Children.Add(new Border { Height = 12, CornerRadius = new CornerRadius(6), Background = C.Pill });
            box.Children.Add(g);
        }
        System.Windows.Automation.AutomationProperties.SetName(box, what);
        box.BeginAnimation(OpacityProperty, new DoubleAnimation(0.75, 0.3, TimeSpan.FromMilliseconds(900)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever });
        return box;
    }

    // ---------- deleting, with Undo ----------

    /** The note deleted a moment ago: hidden, and really deleted once the Undo bar goes. */
    private long? pendingDelete;
    private DispatcherTimer? undoTimer;

    private void DeleteNote(long id)
    {
        CommitDelete(); // an earlier one can't be undone any more
        NotePlayer.Stop(false);
        pendingDelete = id;
        undoTimer ??= new DispatcherTimer(TimeSpan.FromSeconds(6), DispatcherPriority.Normal, (_, _) => CommitDelete(), Dispatcher);
        undoTimer.Stop();
        undoTimer.Start();
        undoBar.Visibility = Visibility.Visible;
        if (openNoteId == id) CloseNote(); else Render();
    }

    /** The real delete of the note waiting on Undo, if there is one. */
    private void CommitDelete()
    {
        undoTimer?.Stop();
        undoBar.Visibility = Visibility.Collapsed;
        if (pendingDelete is not { } id) return;
        pendingDelete = null;
        Notes.Delete(id);
    }

    private void UndoDelete()
    {
        undoTimer?.Stop();
        undoBar.Visibility = Visibility.Collapsed;
        pendingDelete = null;
        Render();
    }

    private void Summarize(Note n, int level, bool voice, bool redo)
    {
        if (!redo && NoteImport.Get(n.Id)?.Summary(level) != null) { Render(); return; }
        RunNote(n.Id, "Summarizing…", () => NoteImport.Summarize(S, n.Id, n.Text, level, voice));
    }

    private Border SummaryPanel(Note n, NoteImport.Info? info, bool voice, string? busy)
    {
        var level = S.NoteSummaryLevel;
        // The length, as a small label that opens a chooser of the five.
        var lengths = new ContextMenu();
        for (var l = 1; l <= 5; l++)
        {
            var lv = l;
            var item = new MenuItem { Header = NoteMedia.LevelNames[l - 1], IsCheckable = true, IsChecked = level == l };
            item.Click += (_, _) =>
            {
                S.NoteSummaryLevel = lv;
                S.Save();
                if (NoteImport.Get(n.Id)?.Summary(lv) == null) Summarize(n, lv, voice, false);
                else Render();
            };
            lengths.Items.Add(item);
        }
        var length = Ui.Stadium(new Border
        {
            Background = Brushes.Transparent, Padding = new Thickness(8, 2, 8, 3), Cursor = Cursors.Hand, ContextMenu = lengths,
            Child = Ui.Text(NoteMedia.LevelNames[level - 1] + " ▾", 13, C.Sub), Margin = new Thickness(8, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center,
        });
        void Choose() { lengths.PlacementTarget = length; lengths.IsOpen = true; }
        length.MouseEnter += (_, _) => length.Background = C.Hover;
        length.MouseLeave += (_, _) => length.Background = Brushes.Transparent;
        length.MouseLeftButtonUp += (_, _) => Choose();
        var box = Ui.Stack(Spaced(Ui.Row(Ui.Text("Summary", 15.5, bold: true), Ui.Keys(length, Choose, "Summary length: " + NoteMedia.LevelNames[level - 1])), 0, 0, 0, 10));
        if (busy == "Summarizing…") box.Children.Add(Skeleton(busy));
        else if (info?.Summary(level) is { } summary)
        {
            box.Children.Add(new TextBox
            {
                Text = summary, IsReadOnly = true, BorderThickness = new Thickness(0), Background = Brushes.Transparent,
                Foreground = C.Text, FontSize = 15.5, FontFamily = C.Sans, TextWrapping = TextWrapping.Wrap, Padding = new Thickness(-2, 0, 0, 0),
            });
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

    private Border TimelinePanel(long id, NoteImport.Info? info, List<NoteMedia.Segment> segments, string? busy)
    {
        var box = Ui.Stack(Ui.Text("Timeline", 15.5, bold: true),
            Spaced(Ui.Text("Every point in the order it was said. Click one to hear it.", 13, C.Sub), 0, 2, 0, 8));
        var points = info?.Index;
        if (busy == "Making the timeline…") box.Children.Add(Skeleton(busy));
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
                // An accent bar at the left marks the point being played (see NoteShow).
                var bar = new Border { Width = 3, CornerRadius = new CornerRadius(1.5), Background = Accent, Margin = new Thickness(0, 2, 8, 2), Visibility = Visibility.Hidden };
                DockPanel.SetDock(bar, Dock.Left);
                var time = Ui.Text(NoteMedia.Clock(p.Time), 14, C.Link);
                time.Width = 52;
                DockPanel.SetDock(time, Dock.Left);
                var text = Ui.Text(p.Text, 14.5);
                var row = new DockPanel { Margin = new Thickness(0, 3, 0, 3), Background = Brushes.Transparent, Cursor = Cursors.Hand };
                row.Children.Add(bar);
                row.Children.Add(time);
                row.Children.Add(text);
                notePoints.Add((p.Time, text, bar));
                var at = p.Time;
                row.MouseLeftButtonUp += (_, _) => NotePlay(at);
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

    /** Changes take effect at once here: Windows changes the speed without restarting the sound. */
    private static readonly bool SmoothSpeed = true;

    /**
     * Play, a position bar with the time gone and the time left under its ends, and the speed. The speed button
     * opens the speed wheel under the bar; turning the mouse wheel over the button changes the speed too, and
     * right-clicking it goes back to 1×.
     */
    private UIElement NotePlayerBar()
    {
        var playing = NotePlayer.Playing && NotePlayer.File == noteFile;
        var play = Ui.Button("", NoteToggle, filled: true, icon: playing ? "pause" : "play");
        var slider = noteSlider = new Slider
        {
            Minimum = 0, Maximum = Math.Max(0.1, noteDuration), IsMoveToPointEnabled = true, Style = Ui.SliderStyle(Accent),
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
        noteRemain = Ui.Text("", 12, C.Sub);
        noteRemain.HorizontalAlignment = HorizontalAlignment.Right;
        var times = new Grid { Margin = new Thickness(0, -2, 0, 0) };
        times.Children.Add(noteElapsed);
        times.Children.Add(noteRemain);
        var middle = Ui.Stack(slider, times);
        middle.Margin = new Thickness(14, 0, 14, 0);
        middle.VerticalAlignment = VerticalAlignment.Center;
        var speed = Ui.Button(NoteSpeedText, () => { noteSpeedOpen = !noteSpeedOpen; playerHost.Child = NotePlayerBar(); });
        noteSpeedLabel = (speed.Child as Panel)?.Children.OfType<TextBlock>().FirstOrDefault();
        System.Windows.Automation.AutomationProperties.SetName(speed, "Playback speed");
        speed.ToolTip = "Click for the speed wheel. Scroll to change it, right-click for 1×.";
        speed.MouseWheel += (_, e) =>
        {
            e.Handled = true;
            NotePickSpeed(NoteMedia.NearestWheel(S.NoteSpeed) + (e.Delta > 0 ? 0.1 : -0.1));
        };
        speed.MouseRightButtonUp += (_, e) => { e.Handled = true; S.NoteAutoSpeed = false; NotePickSpeed(1); };
        var g = new Grid { Margin = new Thickness(24, 10, 24, 12) };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.Children.Add(play);
        Grid.SetColumn(middle, 1); g.Children.Add(middle);
        Grid.SetColumn(speed, 2); g.Children.Add(speed);
        NoteShow(slider.Value);
        var all = Ui.Stack(g);
        if (noteSpeedOpen) all.Children.Add(NoteSpeedDrawer());
        return new Border { Background = C.Card, BorderBrush = C.Line, BorderThickness = new Thickness(0, 1, 0, 0), Child = all };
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
        var auto = new MenuItem { Header = "Auto speed", IsCheckable = true };
        auto.Click += (_, _) => NoteSetAuto(!S.NoteAutoSpeed);
        var aim = new MenuItem { Header = "Auto speed aims for" };
        var paces = NoteMedia.TargetWpm.Select(w =>
        {
            var item = new MenuItem { Header = $"{w} words a minute", IsCheckable = true };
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
    private UIElement NoteSpeedDrawer()
    {
        var wheel = SpeedWheel(S.NoteSpeed, NotePickSpeed);
        var auto = Ui.SettingRow("Auto speed", "Speeds up where the talking is slow, never below 1×", Ui.Switch(S.NoteAutoSpeed, NoteSetAuto));
        auto.Margin = new Thickness(0, 0, 0, 4);
        var side = Ui.Stack(auto);
        if (S.NoteAutoSpeed)
        {
            var menu = new ContextMenu();
            foreach (var w in NoteMedia.TargetWpm)
            {
                var item = new MenuItem { Header = $"{w} words a minute", IsCheckable = true, IsChecked = w == S.NoteTargetWpm };
                item.Click += (_, _) => NoteSetTargetWpm(w);
                menu.Items.Add(item);
            }
            Border pace = null!;
            pace = Ui.Button($"Aim for {S.NoteTargetWpm} words a minute ▾", () => { menu.PlacementTarget = pace; menu.IsOpen = true; });
            side.Children.Add(pace);
        }
        else side.Children.Add(Ui.Text("Scroll or drag the wheel to pick a speed, 0.5× to 4×.", 13, C.Sub));
        side.Margin = new Thickness(20, 0, 0, 0);
        side.VerticalAlignment = VerticalAlignment.Center;
        var g = new Grid { Margin = new Thickness(24, 0, 24, 14) };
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
            Padding = new Thickness(4), Width = 92, Child = rows, Focusable = true, Cursor = Cursors.SizeNS,
        };
        void Paint()
        {
            rows.Children.Clear();
            for (var k = 2; k >= -2; k--)
            {
                var j = i + k;
                rows.Children.Add(new TextBlock
                {
                    Text = j >= 0 && j < speeds.Length ? NoteMedia.SpeedLabel(speeds[j]) : "", Height = rowH,
                    FontSize = k == 0 ? 17 : 13, FontWeight = k == 0 ? FontWeights.SemiBold : FontWeights.Normal,
                    Foreground = k == 0 ? C.Text : C.Sub, Opacity = k == 0 ? 1 : Math.Abs(k) == 1 ? 0.85 : 0.5,
                    HorizontalAlignment = HorizontalAlignment.Center, FontFamily = C.Sans,
                    Background = k == 0 ? C.Pill : null, Padding = new Thickness(10, 1, 10, 1),
                });
            }
            System.Windows.Automation.AutomationProperties.SetName(box, "Speed " + NoteMedia.SpeedLabel(speeds[i]));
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
        box.MouseWheel += (_, e) => { e.Handled = true; Move(e.Delta > 0 ? 1 : -1); };
        box.KeyDown += (_, e) =>
        {
            if (e.Key == Key.Up) { e.Handled = true; Move(1); }
            else if (e.Key == Key.Down) { e.Handled = true; Move(-1); }
        };
        double? downY = null;
        var dragged = false;
        box.MouseLeftButtonDown += (_, e) => { downY = e.GetPosition(box).Y; dragged = false; box.CaptureMouse(); box.Focus(); e.Handled = true; };
        box.MouseMove += (_, e) =>
        {
            if (downY is not { } y0 || e.LeftButton != MouseButtonState.Pressed) return;
            var steps = (int)((y0 - e.GetPosition(box).Y) / rowH);
            if (steps == 0) return;
            dragged = true;
            Move(steps);
            downY = y0 - steps * rowH;
        };
        box.MouseLeftButtonUp += (_, e) =>
        {
            box.ReleaseMouseCapture();
            if (!dragged && downY is { } y) Move(2 - (int)Math.Clamp((y - 4) / rowH, 0, 4)); // a click on a speed above or below
            downY = null;
            e.Handled = true;
        };
        return box;
    }

    /** Auto speed, about twice a second while playing: glide toward the speed that suits the talking at [at]. */
    private void NoteAutoStep(double at)
    {
        if (!S.NoteAutoSpeed) return;
        var now = DateTime.Now;
        if ((now - noteAutoAt).TotalSeconds < (SmoothSpeed ? 0.5 : 2.5)) return;
        var dt = noteAutoAt == default ? 1 : (now - noteAutoAt).TotalSeconds;
        var want = NoteMedia.AutoSpeed(NoteMedia.PaceAt(noteWords, at, quiet: noteSilence), S.NoteTargetWpm);
        var next = NoteMedia.Glide(noteAutoNow, want, dt);
        if (Math.Abs(next - noteAutoNow) < (SmoothSpeed ? 0.01 : 0.1)) { noteAutoAt = now; return; }
        // Where changing speed restarts the sound, it waits for a gap between words.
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
        if (S.NoteAutoSpeed && !NotePlayer.Playing) { noteAutoNow = Math.Max(1, noteAutoNow); noteAutoAt = default; }
        NotePlayer.Play(noteFile, from, NoteSpeedNow);
    }

    private void NotePlayerChanged() => Dispatcher.BeginInvoke(() =>
    {
        if (NotePlayer.Error is { } err) Toast("Windows can't play this recording: " + err);
        if (NotePlayer.Playing) noteTimer.Start(); else noteTimer.Stop();
        if (openNoteId != null && noteFile != null && playerHost.Visibility == Visibility.Visible) playerHost.Child = NotePlayerBar();
        NoteChip();
    });

    /** About 20 times a second while playing: jumps over a cut, moves the bar and lights up the word being said. */
    private void NoteTick()
    {
        if (!NotePlayer.Playing || NotePlayer.File != noteFile) { noteTimer.Stop(); return; }
        // Following the word: an easing step toward where the page should be.
        if (noteScrollTo is { } target)
        {
            var gap = target - scroller.VerticalOffset;
            scroller.ScrollToVerticalOffset(Math.Abs(gap) < 1 ? target : scroller.VerticalOffset + gap * 0.25);
            if (Math.Abs(gap) < 1) noteScrollTo = null;
        }
        var at = NotePlayer.Position;
        if (NoteMedia.SkipTo(noteCuts, at) is { } to)
        {
            if (to >= noteDuration - 0.05) { NotePlayer.Pause(); NotePlayer.Seek(0); NoteShow(0); return; }
            NotePlayer.Seek(to);
            at = to;
        }
        NoteShow(at);
        NoteAutoStep(at);
    }

    private void NoteShow(double at)
    {
        if (noteSlider != null) { noteSliderSetting = true; noteSlider.Value = at; noteSliderSetting = false; }
        if (noteElapsed != null && noteRemain != null)
        {
            noteElapsed.Text = NoteMedia.Clock(at);
            noteRemain.Text = "-" + NoteMedia.Clock(Math.Max(0, noteDuration - at));
        }
        // The timeline point being played: the last one at or before the position.
        var now = NotePlayer.File == noteFile ? notePoints.FindLastIndex(p => p.Time <= at + 0.02) : -1;
        if (now != noteNow)
        {
            if (noteNow >= 0 && noteNow < notePoints.Count) { notePoints[noteNow].Bar.Visibility = Visibility.Hidden; notePoints[noteNow].Text.FontWeight = FontWeights.Normal; }
            noteNow = now;
            if (now >= 0) { notePoints[now].Bar.Visibility = Visibility.Visible; notePoints[now].Text.FontWeight = FontWeights.SemiBold; }
        }
        var i = NotePlayer.File == noteFile ? NoteMedia.WordAt(noteWords, at + 0.02) : -1;
        if (i == noteLit) return;
        if (noteLit >= 0 && noteLit < noteRuns.Count) noteRuns[noteLit].Background = noteRuns[noteLit].FontWeight == FontWeights.SemiBold ? HitBrush : null; // searched-for words stay marked
        noteLit = i;
        if (i >= 0 && i < noteRuns.Count) noteRuns[i].Background = new SolidColorBrush(Color.FromArgb(0x55, 0x6E, 0xA8, 0xFE));
        if (noteFollow && NotePlayer.Playing) NoteScrollToWord(false);
    }

    // ---------- following the word being played ----------

    /** Playback keeps the lit word in view until the page is scrolled by hand; "Back to playing" turns it on again. */
    private bool noteFollow = true;
    private double? noteScrollTo;

    /**
     * Aims the page so the lit word sits about a third of the way down: only once it has left a comfortable band
     * (always, when [now]), and smoothly, a step on each tick.
     */
    private void NoteScrollToWord(bool now)
    {
        if (noteText == null || noteLit < 0 || noteLit >= noteRuns.Count) return;
        try
        {
            var r = noteRuns[noteLit].ContentStart.GetCharacterRect(System.Windows.Documents.LogicalDirection.Forward);
            if (r.IsEmpty) return;
            var y = noteText.TransformToVisual(scroller).Transform(r.TopLeft).Y;
            var h = scroller.ViewportHeight;
            if (!now && y > h * 0.12 && y + r.Height < h * 0.65) return;
            noteScrollTo = Math.Clamp(scroller.VerticalOffset + y - h / 3, 0, scroller.ScrollableHeight);
        }
        catch (InvalidOperationException) { } // not laid out yet
    }

    private void NoteUnfollow()
    {
        if (openNoteId == null || !noteFollow || !NotePlayer.Playing) return; // scrolling while paused leaves it on for the next play
        noteFollow = false;
        noteScrollTo = null;
        NoteChip();
    }

    private void NoteFollowAgain()
    {
        noteFollow = true;
        NoteChip();
        NoteScrollToWord(true);
    }

    /** "Back to playing" shows only while a note plays and the page isn't following it. */
    private void NoteChip() =>
        followChip.Visibility = openNoteId != null && noteFile != null && !noteFollow && NotePlayer.Playing && NotePlayer.File == noteFile
            ? Visibility.Visible : Visibility.Collapsed;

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
            body.MaxHeight = 14.5 * 1.4 * 3;
            body.TextTrimming = TextTrimming.CharacterEllipsis;
            var item = new Border
            {
                Padding = new Thickness(22, 15, 22, 15), Background = Brushes.Transparent, Cursor = Cursors.Hand,
                Child = Ui.Stack(Ui.Text($"“{sn.Trigger}”", 16, bold: true), body),
            };
            item.MouseEnter += (_, _) => item.Background = C.Hover;
            item.MouseLeave += (_, _) => item.Background = Brushes.Transparent;
            item.MouseLeftButtonUp += (_, _) => { editing = sn; editingNew = false; Render(); scroller.ScrollToTop(); };
            return (UIElement)Ui.Keys(item, () => { editing = sn; editingNew = false; Render(); scroller.ScrollToTop(); }, sn.Trigger);
        }).ToArray();
        col.Children.Add(Ui.List(rows));
    }

    private FrameworkElement SnippetEditor(Snippet? existing)
    {
        var (tBox, trig) = Ui.Field(existing?.Trigger ?? "", "Trigger phrase you'll say");
        var (bBox, body) = Ui.Field(existing?.Text ?? "", "Text to insert", multiLine: true);
        void Close() { editing = null; editingNew = false; Render(); }
        var buttons = new List<UIElement>
        {
            Ui.Button("Save", () =>
            {
                var t = trig.Text.Trim();
                if (t.Length == 0 || body.Text.Trim().Length == 0) { Toast("Add a trigger and some text"); return; }
                S.Snippets.RemoveAll(x => x == existing || string.Equals(x.Trigger, t, StringComparison.OrdinalIgnoreCase));
                S.Snippets.Add(new Snippet(t, body.Text));
                S.Save();
                Close();
            }, filled: true),
            Ui.Button("Cancel", Close),
        };
        if (existing != null) buttons.Add(Ui.Button("Delete", () => { S.Snippets.Remove(existing); S.Save(); Close(); }));
        var row = Ui.Row(buttons.ToArray());
        foreach (FrameworkElement b in row.Children) b.Margin = new Thickness(0, 0, 8, 0);
        var card = Ui.Card(Ui.Stack(
            Ui.Text(existing == null ? "New snippet" : "Edit snippet", 17, bold: true),
            Spaced(tBox, 0, 12, 0, 0), Spaced(bBox, 0, 10, 0, 14), row), 20);
        Dispatcher.BeginInvoke(() => trig.Focus());
        return card;
    }

    // ---------- Style ----------

    private void BuildStyle(StackPanel col)
    {
        Intro(col, "Style", "How the cleanup model writes what you say, per kind of app. Tokalot checks which app you're in when you press Ctrl+Win.");
        if (!S.CleanupReady)
        {
            var warn = Ui.Card(Ui.Text("AI cleanup isn't active, so styles won't apply yet. Pick a cleanup model and add its key in Settings.", 15, C.Warn), 18);
            warn.Cursor = Cursors.Hand;
            warn.MouseLeftButtonUp += (_, _) => OpenSettingsAt(SpeechCategory);
            col.Children.Add(Spaced(warn, 0, 0, 0, 16));
        }

        col.Children.Add(Spaced(Ui.List(Ui.SettingRow("Polish my wording",
            "Off: your own words are kept, with fillers removed and punctuation and formatting fixed. On: the AI may also tighten and clarify what you said, " +
            "and for a few seconds after each dictation Ctrl+Win+Z puts your own words back.",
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
            t.MouseLeftButtonUp += (_, _) => { styleTab = id; Render(); };
            tabs.Children.Add(Ui.Keys(t, () => { styleTab = id; Render(); }, c.Label));
        }
        col.Children.Add(Spaced(tabs, 0, 0, 0, 4));
        var cat = Catalog.CategoryById(styleTab);
        col.Children.Add(Spaced(Ui.Text(cat.Blurb, 14, C.Sub), 4, 0, 0, 12));

        var current = S.StyleFor(cat);
        col.Children.Add(Ui.List(Catalog.Styles.Select(st => (UIElement)Ui.Choice(st.Label, st.Example, current.Id == st.Id, () =>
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
                row.MouseEnter += (_, _) => row.Background = C.Hover;
                row.MouseLeave += (_, _) => row.Background = Brushes.Transparent;
                var menu = new ContextMenu();
                foreach (var c in Catalog.Categories)
                {
                    var mi = new MenuItem { Header = c.Label, IsCheckable = true, IsChecked = c.Id == appCat.Id };
                    var id = c.Id;
                    mi.Click += (_, _) => { S.AppOverrides[e.AppKey] = id; S.Save(); Render(); };
                    menu.Items.Add(mi);
                }
                row.ContextMenu = menu;
                row.MouseLeftButtonUp += (_, _) => { menu.PlacementTarget = row; menu.IsOpen = true; };
                return (UIElement)Ui.Keys(row, () => { menu.PlacementTarget = row; menu.IsOpen = true; }, e.AppLabel);
            }).ToArray();
            col.Children.Add(Ui.List(rows));
        }

        if (!col.Children.OfType<ColBreak>().Any()) col.Children.Add(new ColBreak());
        col.Children.Add(Spaced(Ui.Heading("Your instructions", 28), 0, 28, 0, 4));
        col.Children.Add(Spaced(Ui.Text("Applies everywhere. E.g. \"Use US spelling\", \"Write numbers as digits\", \"Never use exclamation points\".", 14, C.Sub), 0, 0, 0, 12));
        var (box, input) = Ui.Field(S.CustomInstructions, "Optional", multiLine: true);
        input.TextChanged += (_, _) => { S.CustomInstructions = input.Text; SaveSoon(); };
        col.Children.Add(box);

        // Rarely used, so folded away at the bottom (same as Android).
        var adv = new StackPanel();
        var arrow = Ui.Text(styleAdvancedOpen ? "▴" : "▾", 15, C.Sub);
        var head = new Border { Background = Brushes.Transparent, Cursor = Cursors.Hand, Child = Ui.SettingRow("Advanced", "Terminal commands (beta)", arrow) };
        void Flip() { styleAdvancedOpen = !styleAdvancedOpen; Render(); }
        head.MouseLeftButtonUp += (_, _) => Flip();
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

    private const string SetupCategory = "Setup", PrivacyPage = "Privacy", SpeechCategory = "Speech & AI", KeysPage = "API keys",
        NotesPage = "Notes", StoragePage = "Storage & stats", ImportsPage = "Imports";

    /** Pages that were folded into another; opening one opens where its settings are now. */
    private static readonly Dictionary<string, string> MovedPages = new() { [KeysPage] = SpeechCategory, ["Recordings & usage"] = StoragePage };

    /** What's typed in the Settings search box, and a setting picked from its results to scroll to and flash. */
    private string settingsQuery = "";
    private string? settingsFind;

    /** Settings pages, in order, each with its sections in the order shown on it. Same pages as the Android app, less what only a phone has. */
    private static readonly (string Name, string[] Sections)[] Pages =
    {
        (SetupCategory, new[] { "Setup" }),
        (PrivacyPage, new[] { "Privacy" }),
        (SpeechCategory, new[] { "Speech to text", "Voice notes and WhatsApp chats", "Offline model", "AI cleanup", "Speed and bad signal", "API keys" }),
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
        (null, new[] { SetupCategory }),
        ("Dictation", new[] { SpeechCategory, "Recording", "AI assistants" }),
        ("Notes", new[] { NotesPage, ImportsPage }),
        ("App", new[] { PrivacyPage, "Appearance", "Sync & backup", StoragePage, "About" }),
    };

    /** Screenshot mode shows every page one after another, so the pictures cover everything. */
    private static readonly bool ShotMode = Environment.GetCommandLineArgs().Skip(1).FirstOrDefault() == "--screenshots";

    /** The Settings page showing on the right. Null until Settings is first opened: then Setup while it isn't finished, else Privacy. */
    private string? settingsPage;

    /** Marks a section's small heading with its title, so Pages can tell where each section starts. */
    private sealed record SectionStart(string Title);

    private static void Section(StackPanel col, string title)
    {
        var l = Ui.Label(title);
        l.Tag = new SectionStart(title);
        col.Children.Add(l);
    }

    /** Opens Settings on one page, for links that send the user there to fix something. */
    internal void OpenSettingsAt(string page)
    {
        settingsPage = MovedPages.TryGetValue(page, out var moved) ? moved : page;
        scroller.ScrollToTop();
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
        var items = col.Children.Cast<UIElement>().ToList();
        col.Children.Clear(); // an element can only have one parent, so let go of them all before moving them
        var sections = new Dictionary<string, List<UIElement>>();
        List<UIElement>? current = null;
        foreach (var e in items)
        {
            if (e is FrameworkElement { Tag: SectionStart start }) sections[start.Title] = current = new List<UIElement>();
            if (current != null) current.Add(e); else col.Children.Add(e);
        }
        var shown = Pages.Where(p => p.Sections.Any(sections.ContainsKey)).ToList();
        if (shown.All(p => p.Name != settingsPage)) settingsPage = SetupComplete ? PrivacyPage : SetupCategory;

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
                    if (i == (skipHeading ? 1 : 0) && title == parts[0] && part[i] is FrameworkElement first)
                        first.Margin = new Thickness(first.Margin.Left, 14, first.Margin.Right, first.Margin.Bottom);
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
        var search = new TextBox { Text = settingsQuery, FontSize = 14.5, Padding = new Thickness(10, 7, 10, 7), Margin = new Thickness(0, 0, 0, 10) };
        System.Windows.Automation.AutomationProperties.SetName(search, "Search settings");
        var hint = Ui.Text("Search settings", 14.5, C.Sub);
        hint.IsHitTestVisible = false;
        hint.Margin = new Thickness(13, 8, 0, 0);
        hint.Visibility = settingsQuery.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        search.TextChanged += (_, _) => { settingsQuery = search.Text; hint.Visibility = search.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed; FillList(); };
        var searchBox = new Grid();
        searchBox.Children.Add(search);
        searchBox.Children.Add(hint);
        FillList();
        var list = Ui.Stack(searchBox, pageList);
        var grid = new Grid { Margin = new Thickness(0, 4, 0, 0) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(250) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(32) });
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.Children.Add(list);
        Grid.SetColumn(body, 2);
        grid.Children.Add(body);
        col.Children.Add(grid);
        if (settingsFind is { } want)
        {
            settingsFind = null;
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () =>
            {
                if (TextBlocks(body).FirstOrDefault(t => t.Text == want) is not { } hit) return;
                // The row: the nearest Grid or Border around the title (a SettingRow is a Grid, a LinkRow a Border).
                FrameworkElement row = hit;
                while (row.Parent is FrameworkElement p) { row = p; if (row is Grid or Border) break; }
                row.BringIntoView();
                var flash = new SolidColorBrush(Color.FromArgb(0x55, 0x6E, 0xA8, 0xFE));
                if (row is Panel panel) panel.Background = flash; else if (row is Border b) b.Background = flash; else return;
                flash.BeginAnimation(SolidColorBrush.OpacityProperty, new DoubleAnimation(1, 0, TimeSpan.FromMilliseconds(1600)) { BeginTime = TimeSpan.FromMilliseconds(300) });
            });
        }
    }

    private static IEnumerable<TextBlock> TextBlocks(object e)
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
    private static List<SettingsSearch.Row> SettingRows(List<(string Name, string[] Sections)> shown, Dictionary<string, List<UIElement>> sections)
    {
        var rows = new List<SettingsSearch.Row>();
        foreach (var (page, titles) in shown)
            foreach (var section in titles)
            {
                if (!sections.TryGetValue(section, out var part)) continue;
                foreach (var e in part.Skip(1))
                    foreach (var t in TextBlocks(e))
                    {
                        var title = t.Text.Trim();
                        if (Math.Abs(t.FontSize - 15) > 0.6 || title.Length is 0 or > 60 || char.IsDigit(title[0]) || title == page) continue;
                        var sub = (t.Parent as Panel)?.Children.OfType<TextBlock>().FirstOrDefault(x => x != t)?.Text ?? "";
                        rows.Add(new SettingsSearch.Row(title, sub, page, titles.Length > 1 && section != page ? $"{page} › {section}" : page));
                    }
            }
        return rows.GroupBy(r => (r.Title, r.Page)).Select(g => g.First()).ToList();
    }

    /** A search result in the list on the left: the setting and where it is. Click it to go there. */
    private FrameworkElement SearchHit(SettingsSearch.Hit h)
    {
        var texts = Ui.Stack(Ui.Text(h.Title, 15, C.Text), Ui.Text(h.Where + (h.Note != null ? " · " + h.Note : ""), 12.5, C.Sub));
        ((TextBlock)texts.Children[1]).TextWrapping = TextWrapping.Wrap;
        var b = new Border { Child = texts, CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 8, 14, 8), Margin = new Thickness(0, 0, 0, 4), Background = Brushes.Transparent, Cursor = Cursors.Hand };
        b.MouseEnter += (_, _) => b.Background = C.Hover;
        b.MouseLeave += (_, _) => b.Background = Brushes.Transparent;
        void Open() { settingsQuery = ""; settingsPage = h.Page; settingsFind = h.Title; scroller.ScrollToTop(); Render(); }
        b.MouseLeftButtonUp += (_, _) => Open();
        return Ui.Keys(b, Open, $"{h.Title}, {h.Where}");
    }

    /** One page in the list on the left: its name and what it's set to. Click it (or Enter) to open it. */
    private FrameworkElement PageItem(string name, bool active)
    {
        var (sub, warn) = PageSummary(name);
        var texts = Ui.Stack(Ui.Text(name, 15.5, C.Text, bold: active));
        if (sub.Length > 0) texts.Children.Add(Ui.Text(sub, 12.5, warn ? C.Warn : C.Sub));
        if (texts.Children.Count > 1 && texts.Children[1] is TextBlock t) t.TextWrapping = TextWrapping.Wrap;
        var b = new Border
        {
            Child = texts, CornerRadius = new CornerRadius(12), Padding = new Thickness(14, 9, 14, 9), Margin = new Thickness(0, 0, 0, 4),
            Background = active ? C.NavActive : Brushes.Transparent, Cursor = Cursors.Hand,
        };
        b.MouseEnter += (_, _) => { if (!active) b.Background = C.Hover; };
        b.MouseLeave += (_, _) => { if (!active) b.Background = Brushes.Transparent; };
        void OpenPage() { settingsPage = name; scroller.ScrollToTop(); Render(); }
        b.MouseLeftButtonUp += (_, _) => OpenPage();
        return Ui.Keys(b, OpenPage, sub.Length > 0 ? $"{name}, {sub}" : name);
    }

    /** The line under a page's name in the list, and whether it needs attention. */
    private (string Text, bool Warn) PageSummary(string name)
    {
        static string OnOff(bool on) => on ? "on" : "off";
        return name switch
        {
            SetupCategory => SetupComplete ? ("All set", false) : ("Add a key or the offline model", true),
            PrivacyPage => (Privacy.Current(S) is { } l ? Privacy.Label(l) : "Custom", false),
            SpeechCategory => Catalog.Services.Count(v => S.Key(v.Id).Length > 0) is var keys
                ? ($"{(S.Stt == "LOCAL" ? "On this computer" : S.SttOption.Label)} · cleanup {(S.Cleanup == "OFF" ? "off" : S.CleanupOption.Label)} · {(keys == 0 ? "no API keys yet" : keys == 1 ? "1 key" : $"{keys} keys")}",
                    keys == 0 && S.Stt != "LOCAL") : ("", false),
            ImportsPage => ImportsSummary(),
            NotesPage => (!S.NotesBeta ? "Off" : string.Join(" · ", new[] { S.NoteAutoSpeed ? "Auto speed" : NoteMedia.SpeedLabel(S.NoteSpeed),
                S.NoteSkipSilence ? "skip silence" : null, S.NoteSkipUms ? "skip ums" : null }.Where(x => x != null)), false),
            "Recording" => ($"Auto-stop {OnOff(S.AutoStop)} · {(S.PreferHeadset ? "headset mic" : S.MicDevice.Length > 0 ? S.MicDevice : "default mic")}", false),
            "Appearance" => (S.Theme switch { "light" => "Light", "dark" => "Dark", _ => "Match Windows" }, false),
            "Sync & backup" => (S.SyncFile.Length == 0 ? "Sync off" : "Sync on", false),
            StoragePage => (S.AudioKeepDays switch { 0 => "Audio not saved", int.MaxValue => "Audio kept forever", var d => $"Audio kept {d} days" }, false),
            "AI assistants" => ($"Read my notes: {OnOff(S.NotesMcp)}", false),
            "About" => ("Tokalot " + Updater.CurrentVersion, false),
            _ => ("", false),
        };
    }

    /** A button showing the current choice; clicking it lists the choices, ticked one first. */
    private static Border MenuButton(string label, string[] items, int selected, Action<int> pick)
    {
        var menu = new ContextMenu();
        for (var i = 0; i < items.Length; i++)
        {
            var at = i;
            var item = new MenuItem { Header = items[i], IsCheckable = true, IsChecked = i == selected };
            item.Click += (_, _) => pick(at);
            menu.Items.Add(item);
        }
        Border b = null!;
        b = Ui.Button(label + " ▾", () => { menu.PlacementTarget = b; menu.IsOpen = true; });
        return b;
    }

    // ---------- Privacy ----------

    /** The privacy levels and the switches they set, on Settings › Privacy and the welcome. */
    private void BuildPrivacy(StackPanel col)
    {
        var level = Privacy.Current(S);
        var rows = Enum.GetValues<Privacy.Level>()
            .Select(l => (UIElement)Ui.Choice(Privacy.Label(l), Privacy.Blurb(l), level == l, () => { if (level != l) SetLevel(l); }))
            .ToList();
        if (level == null) rows.Add(Ui.Choice("Custom", "Your own mix of the switches below.", true, () => { }));
        col.Children.Add(Ui.List(rows.ToArray()));
        col.Children.Add(Spaced(Ui.Text("What's on", 14, C.Sub), 4, 16, 0, 8));
        col.Children.Add(Ui.List(Privacy.Here
            .Select(w => (UIElement)Ui.SettingRow(w.Title, w.Note, Ui.Switch(w.IsOn(S), v => { w.Set(S, v); PrivacyChanged(); })))
            .ToArray()));
    }

    /** Sent reports (every line of each one that left this PC) and Send to developer for the app's log. */
    private void BuildReports(StackPanel col)
    {
        var sent = Reports.SentList();
        var list = new StackPanel { Visibility = Visibility.Collapsed, Margin = new Thickness(0, 8, 0, 0) };
        if (sent.Count == 0) list.Children.Add(Spaced(Ui.Text("Nothing has been sent from this PC. When Send problem reports is on, each report shows here with every line that went.", 13, C.Sub), 4, 0, 0, 0));
        foreach (var r in sent)
        {
            var body = new TextBox
            {
                Text = r.Text, IsReadOnly = true, TextWrapping = TextWrapping.Wrap, FontSize = 11.5, FontFamily = new FontFamily("Consolas"), Foreground = C.Sub,
                Background = C.Field, BorderThickness = new Thickness(0), Padding = new Thickness(12), MaxHeight = 320,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Visibility = Visibility.Collapsed, Margin = new Thickness(0, 4, 0, 8),
            };
            list.Children.Add(Ui.List(Ui.LinkRow(r.Title, r.At.ToString("MMM d, h:mm tt", System.Globalization.CultureInfo.InvariantCulture), () =>
                body.Visibility = body.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible)));
            list.Children.Add(body);
        }
        if (sent.Count > 0) list.Children.Add(Spaced(Ui.Button("Clear list", () => { Reports.ClearSent(); Render(); }), 0, 4, 0, 0));
        col.Children.Add(Spaced(Ui.List(
            Ui.LinkRow("Sent reports", sent.Count == 0 ? "None sent from this PC yet" : $"{sent.Count} sent from this PC. See every line.", () =>
                list.Visibility = list.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible),
            Ui.LinkRow("Send the app log to the developer", "For a problem that's hard to explain: times, settings names and errors, never what you said", async () =>
            {
                if (!Ui.Dialog(this, "Tokalot's log goes to the developer as an anonymous problem report: start-ups, timings, settings names and errors. Never what you said or pasted. You'll see it under Sent reports.", "Send", title: "Send the log?")) return;
                var ok = await Reports.SendLog("App log", Reports.ReadLog());
                Ui.Dialog(this, ok ? "Log sent. Thank you!" : "Couldn't send it just now. Try again when you're online.", cancel: null);
                if (ok) Render();
            })), 0, 12, 0, 0));
        col.Children.Add(list);
    }

    private void SetLevel(Privacy.Level l)
    {
        var days = Privacy.KeepDays(l);
        if (days < S.AudioKeepDays && AudioStore.TotalBytes() > 0 && !Ui.Dialog(this,
                days == 0 ? $"{Privacy.Label(l)} doesn't keep recordings. Delete all saved recordings now? Transcripts stay."
                    : $"{Privacy.Label(l)} keeps recordings for {days} days. Delete older ones now? Transcripts stay.", "Delete")) return;
        Privacy.Apply(S, l);
        PrivacyChanged();
    }

    /** After a privacy switch changed: on-device speech needs its model, so the download starts if it isn't here. */
    private void PrivacyChanged()
    {
        S.Save();
        if (S.Stt == "LOCAL" && !ModelManager.IsReady && modelDownloading == null) StartDownload(ModelManager.Of(S.LocalModel));
        else Render();
    }

    /** How long recordings are kept, on Recordings & usage and on Privacy. */
    private Border KeepList() =>
        Ui.List(new[] { (0, "Don't save audio"), (7, "Keep 7 days"), (30, "Keep 30 days"), (int.MaxValue, "Keep forever") }
            .Select(t => (UIElement)Ui.Choice(t.Item2, "", S.AudioKeepDays == t.Item1, () =>
            {
                if (t.Item1 < S.AudioKeepDays && AudioStore.TotalBytes() > 0 && !Ui.Dialog(this,
                        t.Item1 == 0 ? "Delete all saved recordings now? Transcripts stay."
                            : $"Delete recordings older than {t.Item1} days now? Transcripts stay.", "Delete")) return;
                S.AudioKeepDays = t.Item1; S.Save();
                Task.Run(() => AudioStore.Prune(t.Item1)).ContinueWith(_ => Dispatcher.BeginInvoke(Render));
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

    private static readonly (string Title, string Text)[] WhatsNewSlides =
    {
        ("WhatsApp chats on this PC", "Export a chat on your phone (in the chat, ⋮ › More › Export chat), get the .zip onto this PC and drag it onto Tokalot, or use Add a recording or chat on Notes. It lands on Home with every voice message transcribed where it was sent."),
        ("One message at a time", "In WhatsApp, right-click a message and pick Copy, then click Tokalot and press Ctrl+V. It lands on Home. A voice message you saved can be dragged onto the window too."),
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
        var right = new List<UIElement>();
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
        scroller.ScrollToTop();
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
            col.Children.Add(Spaced(Spread(Link("Skip setup", FinishWelcome), Ui.Button("Next", () => { welcomeStep = 1; scroller.ScrollToTop(); Render(); }, filled: true)), 0, 22, 0, 0));
            return;
        }
        col.Children.Add(Ui.Heading("Set it up", 36));
        col.Children.Add(Spaced(Ui.Text("Then hold Ctrl+Win in any app and talk.", 15, C.Sub), 0, 6, 0, 18));
        var rows = new List<UIElement>();
        if (S.Stt == "LOCAL")
        {
            var active = ModelManager.Active;
            var text = active != null ? active.Label + " downloaded" : downloadPct != null ? $"Downloading {downloadPct}%" : downloadError != null ? "Failed: " + downloadError : "Speech to text runs on this computer.";
            var st = Ui.Text(text, 13.5, active != null ? C.Good : C.Sub);
            modelStatus = st;
            var m = ModelManager.Of(S.LocalModel);
            rows.Add(Spaced(Spread(Ui.Stack(Ui.Text("Offline model (" + m.Label + ")", 15.5), st),
                active != null || downloadPct != null ? new Border() : Ui.Button("Download", () => StartDownload(m), filled: true)), 20, 13, 16, 13));
        }
        rows.Add(Ui.SettingRow("Start with Windows", Updater.CanUpdate ? "Runs quietly in the tray so Ctrl+Win always works." : "Available in the installed version.",
            Ui.Switch(S.LaunchAtStartup, v => { S.LaunchAtStartup = v; S.Save(); if (Updater.CanUpdate) Startup.Apply(v); })));
        col.Children.Add(Ui.List(rows.ToArray()));

        // The keys the chosen services need, pasted right here.
        foreach (var id in new[] { S.SttOption.Service, S.CleanupOption.Service }.Where(v => v != null).Distinct())
        {
            var (_, name, page) = Catalog.Services.First(v => v.Id == id);
            var (box, input) = Ui.Secret(S.Key(id), "Paste key");
            input.PasswordChanged += (_, _) => { S.SetKey(id!, input.Password); SaveSoon(); };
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

    private void BuildSettings(StackPanel col)
    {
        col.Children.Add(Spaced(Ui.Heading("Settings"), 0, 0, 0, 8));
        col.Children.Add(new HeaderEnd());

        // --- Setup
        Section(col, "Setup");
        UIElement Status(string title, bool done, string doneText, string notDone, UIElement? action = null)
        {
            var st = Ui.Text(done ? doneText : notDone, 13.5, done ? C.Good : C.Warn);
            if (title.StartsWith("Offline")) modelStatus = st;
            return Spaced(Spread(Ui.Stack(Ui.Text(title, 15.5), st), action ?? new Border()), 20, 13, 16, 13);
        }
        var hookOk = App.Current.Controller?.HotkeyWorks ?? true;
        var active = ModelManager.Active;
        var modelText = active != null ? active.Label + " downloaded" : downloadPct != null ? $"Downloading {downloadPct}%" : downloadError != null ? "Failed: " + downloadError : "Not downloaded";
        col.Children.Add(Ui.List(
            Status("Ctrl+Win shortcut", hookOk, "Working", "Not working. Restart Tokalot."),
            Status("Speech-to-text key", S.CloudSttReady, "Added", "Add a Groq key (free)",
                S.CloudSttReady ? null : Ui.Button("Add key", () => OpenSettingsAt(KeysPage))),
            Status("Offline backup model", active != null || downloadPct != null, modelText, modelText,
                active != null || downloadPct != null ? null : Ui.Button("Download", () => StartDownload(ModelManager.Of(S.LocalModel)))),
            Ui.SettingRow("Start with Windows", Updater.CanUpdate ? "Runs quietly in the tray so Ctrl+Win always works." : "Available in the installed version.",
                Ui.Switch(S.LaunchAtStartup, v => { S.LaunchAtStartup = v; S.Save(); if (Updater.CanUpdate) Startup.Apply(v); }))));
        col.Children.Add(Spaced(Ui.Text("Windows asks before any app can use the microphone. If dictation hears nothing, check Settings › Privacy & security › Microphone and allow desktop apps.", 13, C.Sub), 4, 8, 0, 0));

        // --- Privacy: the level, and every switch a level sets (see Privacy)
        Section(col, "Privacy");
        col.Children.Add(Spaced(Ui.Text("A level sets everything below at once. Then change any switch you like: a change made here or on another page shows up here too.", 14, C.Sub), 4, 0, 0, 10));
        BuildPrivacy(col);
        BuildReports(col);
        col.Children.Add(Spaced(Ui.Text("Keep recordings", 14, C.Sub), 4, 16, 0, 8));
        col.Children.Add(KeepList());
        col.Children.Add(Spaced(Ui.Text("At every level there's no Tokalot account, your keys stay on this PC, and dictations go only to the services you picked. Problem reports never include what you say.", 13, C.Sub), 4, 8, 0, 0));

        // --- Appearance
        Section(col, "Appearance");
        col.Children.Add(Ui.List(new[] { ("system", "Match Windows"), ("light", "Light"), ("dark", "Dark") }
            .Select(t => (UIElement)Ui.Choice(t.Item2, "", S.Theme == t.Item1, () =>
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
                BorderBrush = on ? C.Text : C.Pill, BorderThickness = new Thickness(on ? 3 : 1), Cursor = Cursors.Hand, ToolTip = name,
            };
            dot.MouseLeftButtonUp += (_, _) => { S.Accent = argb; S.Save(); Render(); };
            swatches.Children.Add(Ui.Keys(dot, () => { S.Accent = argb; S.Save(); Render(); }, name + " accent"));
        }
        col.Children.Add(swatches);

        // --- Recording indicator
        Section(col, "Recording indicator");
        col.Children.Add(Ui.List(IndicatorView.Styles.Select(id => (UIElement)IndicatorRow(id)).ToArray()));
        var dockRow = Ui.Row(Ui.Text("Edge", 14, C.Sub));
        ((FrameworkElement)dockRow.Children[0]).Margin = new Thickness(4, 0, 12, 0);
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
        var notesRows = new List<UIElement>
        {
            Ui.SettingRow("Notes", "A Notes page, a tray item and Ctrl+Shift+Win to dictate a note without a text box. Each dictation is saved as its own note and copied to the clipboard, and recordings you add are transcribed into notes you can summarize. Note text goes in sync when it's set up.",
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
                Ui.Text("Hold Ctrl+Win while you talk and let go to paste. Or tap Ctrl+Win once for hands-free, then tap again to finish. Esc cancels.", 13.5, C.Sub)), 20, 13, 18, 13),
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
            col.Children.Add(Ui.List(Tones.Sets.Select(t => (UIElement)Ui.Choice(t.Label, t.Note, Tones.Valid(S.SoundSet) == t.Id, () =>
            {
                Sounds.Play(Sounds.Kind.Start, t.Id);
                if (S.SoundSet == t.Id) return;
                S.SoundSet = t.Id; S.Save(); Render();
            })).ToArray()));
        }

        // --- Microphone
        Section(col, "Microphone");
        List<Mic> mics;
        try { mics = Recorder.Mics(); } catch { mics = new(); }
        var micRows = new List<UIElement>
        {
            Ui.SettingRow("Prefer a headset when one is connected", "A Bluetooth or wired headset's mic is used whenever it's connected, for dictation and voice notes. Otherwise the mic below.",
                Ui.Switch(S.PreferHeadset, v => { S.PreferHeadset = v; S.Save(); Render(); })),
            Ui.Choice("System default", "Whatever Windows has set as the default microphone.", S.MicDevice.Length == 0, () => { S.MicDevice = ""; S.Save(); Render(); }),
        };
        foreach (var m in mics)
            micRows.Add(Ui.Choice(m.Name, m.Headset ? "Headset" : "", S.MicDevice == m.Id, () => { S.MicDevice = m.Id; S.Save(); Render(); }));
        if (S.MicDevice.Length > 0 && mics.All(m => m.Id != S.MicDevice))
            micRows.Add(Ui.Choice(S.MicDevice, "Not connected right now, so the default is used.", true, () => { }));
        col.Children.Add(Ui.List(micRows.ToArray()));

        // --- Speed
        Section(col, "Speed and bad signal");
        var speedRows = new List<UIElement>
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
        var timings = Dictation.Recent;
        speedRows.Add(Spaced(Ui.Stack(
            Ui.Text("Last dictations", 15.5),
            Ui.Text(timings.Length == 0 ? "Nothing yet since Tokalot started. Dictate something, then reopen Settings." : string.Join("\n", timings.Take(8)), 13, C.Sub)), 20, 13, 18, 13));
        col.Children.Add(Ui.List(speedRows.ToArray()));
        if (timings.Length > 0)
            col.Children.Add(Spaced(Ui.Button("Copy timings", () => { try { Clipboard.SetText(string.Join("\r\n", timings)); Toast("Copied"); } catch { } }), 0, 10, 0, 0));

        // --- Speech to text
        Section(col, "Speech to text");
        col.Children.Add(Ui.List(Catalog.Stt.Select(o =>
        {
            var needsKey = o.Service != null && S.Key(o.Service).Length == 0;
            return (UIElement)Ui.Choice(o.Label, o.Note + (needsKey ? " Needs a key." : ""), S.Stt == o.Id, () => { S.Stt = o.Id; S.Save(); Render(); });
        }).ToArray()));
        if (S.Stt != "LOCAL") col.Children.Add(ModelField(S.SttModelPinned(S.SttOption), S.SttModel(S.SttOption), v => { S.SttModels[S.Stt] = v.Trim(); SaveSoon(); }));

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
        }.Select(o =>
        {
            var service = o.Id is "" or "LOCAL" ? null : Catalog.SttById(o.Id).Service;
            var needsKey = service != null && S.Key(service).Length == 0;
            return (UIElement)Ui.Choice(o.Label, o.Note + (needsKey ? " Needs a key." : ""), S.ImportStt == o.Id, () => { S.ImportStt = o.Id; S.Save(); Render(); });
        }).ToArray()));

        // --- Offline model
        Section(col, "Offline model");
        col.Children.Add(Ui.List(ModelManager.All.Select(m =>
        {
            var state = modelDownloading == m ? "Downloading…"
                : ModelManager.IsDownloaded(m) ? "Downloaded"
                : modelDownloading == null && downloadError != null && S.LocalModel == m.Id ? "Download failed: " + downloadError
                : "Click to download";
            return (UIElement)Ui.Choice(m.Label, m.Note + "\n" + state, S.LocalModel == m.Id, () =>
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

        // --- Cleanup
        Section(col, "AI cleanup");
        col.Children.Add(Ui.List(Catalog.Cleanup.Select(o =>
        {
            var needsKey = o.Service != null && S.Key(o.Service).Length == 0;
            return (UIElement)Ui.Choice(o.Label, o.Note + (needsKey ? " Needs a key." : ""), S.Cleanup == o.Id, () => { S.Cleanup = o.Id; S.Save(); Render(); });
        }).ToArray()));
        if (S.Cleanup != "OFF")
        {
            col.Children.Add(ModelField(S.CleanupModelPinned(S.CleanupOption), S.CleanupModel(S.CleanupOption), v => { S.CleanupModels[S.Cleanup] = v.Trim(); SaveSoon(); }));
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
            input.PasswordChanged += (_, _) => { S.SetKey(id, input.Password); SaveSoon(); };
            var pageLink = Link("Get one at " + page, () => Open("https://" + page));
            pageLink.FontSize = 13;
            keys.Children.Add(Spaced(Ui.Text(name, 15.5, bold: true), 0, keys.Children.Count == 0 ? 0 : 16, 0, 0));
            keys.Children.Add(pageLink);
            keys.Children.Add(Spaced(box, 0, 6, 0, 0));
        }
        col.Children.Add(Ui.Card(keys, 20));
        col.Children.Add(Spaced(Ui.Text("Keys are stored only on this PC, encrypted with your Windows account. They never leave it unless you turn on Sync (in Sync & backup) and choose to include them.", 13, C.Sub), 4, 8, 0, 0));

        // --- Recordings
        Section(col, "Recordings");
        col.Children.Add(KeepList());
        var mb = AudioStore.TotalBytes() / 1_048_576.0;
        col.Children.Add(Spaced(Spread(Ui.Text($"Using {mb:0.0} MB", 14, C.Sub), Ui.Button("Delete all", () =>
        {
            if (!Ui.Dialog(this, "Delete all saved recordings? Transcripts stay.", "Delete")) return;
            Player.Stop(false);
            AudioStore.Prune(0);
            Render();
        })), 4, 10, 0, 0));

        // --- Sync (optional)
        Section(col, "Sync");
        BuildSync(col);

        // --- AI assistants (optional)
        Section(col, "AI assistants");
        var mcpInfo = Ui.Button("", () => Ui.Dialog(this, NotesMcp.Help, "Got it", cancel: null, title: "Connect an AI assistant"), icon: "info", bare: true);
        mcpInfo.Margin = new Thickness(0, 0, 8, 0);
        mcpInfo.ToolTip = "How to connect an AI assistant";
        System.Windows.Automation.AutomationProperties.SetName(mcpInfo, "How to connect an AI assistant");
        col.Children.Add(Ui.List(
            Ui.SettingRow("Let AI assistants read my notes", "Off by default. Claude Desktop, Claude Code and other MCP apps on this PC can search and read your voice notes. Read-only.",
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
        ((FrameworkElement)backupRow.Children[0]).Margin = new Thickness(0, 0, 10, 0);
        col.Children.Add(Spaced(backupRow, 0, 12, 0, 0));
        col.Children.Add(Spaced(Ui.Text("Saves one .zip file wherever you choose: Documents, OneDrive, a USB stick, etc.", 13, C.Sub), 4, 8, 0, 0));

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
            return (UIElement)box;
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
            col.Children.Add(Spaced(Ui.List((UIElement)box), 0, 12, 0, 0));
            col.Children.Add(Spaced(Ui.Text("Each device adds its own counts to the sync file when it syncs.", 13, C.Sub), 4, 8, 0, 0));
        }

        // --- About: the version and updates on one card, the links as rows on another, the privacy line under them.
        Section(col, "About");
        var about = new StackPanel();
        about.Children.Add(Ui.Text("Tokalot for Windows", 17, bold: true));
        about.Children.Add(Ui.Text("Version " + Updater.CurrentVersion + (RuntimeInformation.ProcessArchitecture == Architecture.Arm64 ? " (ARM64)" : ""), 13.5, C.Sub));
        // A new version can be installed from here too, not only from the banner on Home.
        var app = App.Current;
        var downloading = app.UpdateProgress != null;
        var status = Ui.Text(app.UpdateVersion == null ? "" : downloading
            ? $"Downloading Tokalot {app.UpdateVersion}… {app.UpdateProgress}%"
            : $"Version {app.UpdateVersion} is available.", 14, C.Sub);
        settingsUpdateText = status;
        var check = Ui.Button(app.UpdateVersion != null && !downloading ? "Check again" : "Check for updates", async () =>
        {
            if (!Updater.CanUpdate) { status.Text = "Updates work in the installed version (TokalotSetup.exe)."; return; }
            status.Text = "Checking…";
            var v = await App.Current.CheckForUpdates();
            if (v != null) Render(); // brings up the Update button
            else status.Text = Updater.LastCheckFailed ? "Couldn't check for updates. Check your connection and try again." : "You're up to date.";
        });
        about.Children.Add(Spaced(status, 0, 12, 0, 0));
        about.Children.Add(Spaced(app.UpdateVersion != null && !downloading
            ? Ui.Row(Ui.Button("Update", () => _ = app.InstallUpdate(), filled: true), Spaced(check, 8, 0, 0, 0))
            : (FrameworkElement)check, 0, 6, 0, 0));
        col.Children.Add(Ui.Card(about, 20));

        var licenses = new TextBox
        {
            Text = Licenses.Text, IsReadOnly = true, TextWrapping = TextWrapping.Wrap, FontSize = 12.5, Foreground = C.Sub,
            Background = C.Field, BorderThickness = new Thickness(0), Padding = new Thickness(12), MaxHeight = 320,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Visibility = Visibility.Collapsed, Margin = new Thickness(0, 8, 0, 0),
        };
        col.Children.Add(Spaced(Ui.List(
            Ui.LinkRow("Open-source licenses", "", () =>
                licenses.Visibility = licenses.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible),
            Ui.LinkRow("Source code", "github.com/sidewinderzz/tokalot", () => Open(Updater.RepoUrl)),
            Ui.LinkRow("Quit Tokalot", "", () => App.Current.Quit())), 0, 12, 0, 0));
        col.Children.Add(licenses);
        col.Children.Add(Spaced(Ui.Text("Your recordings, history and keys stay on this PC. Dictations go only to the speech and cleanup services you chose, with your own keys. No Tokalot accounts or tracking; problem reports, if on, are anonymous and never include your words. The Ctrl+Win listener only watches for that shortcut; it never records your typing.", 13, C.Sub), 4, 12, 0, 0));

        BuildPages(col);
    }

    /** One choosable indicator style with a live preview on a little dark "screen". */
    private UIElement IndicatorRow(string id)
    {
        var (name, desc) = IndicatorView.Info(id);
        var selected = S.IndicatorStyle == id;
        var start = DateTime.UtcNow;
        var view = new IndicatorView
        {
            Look = id, Dock = "bottom", Scale = 0.85, CurrentMode = IndicatorView.Mode.Listening, PauseWhenInactive = true,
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
        row.MouseEnter += (_, _) => row.Background = C.Hover;
        row.MouseLeave += (_, _) => row.Background = Brushes.Transparent;
        void Pick()
        {
            S.IndicatorStyle = id;
            S.Save();
            App.Current.Controller?.RefreshIndicator();
            Render();
        }
        row.MouseLeftButtonUp += (_, _) => Pick();
        return Ui.Keys(row, Pick, name);
    }

    /** pinned: the name typed here ("" = automatic); inUse: the model dictation uses right now. */
    private static UIElement ModelField(string pinned, string inUse, Action<string> save)
    {
        var (box, input) = Ui.Field(pinned, "Automatic: " + inUse);
        input.TextChanged += (_, _) => save(input.Text); // empty = automatic: the newest model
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
        Task.Run(() => ModelManager.Download(m, progress)).ContinueWith(t => Dispatcher.BeginInvoke(() =>
        {
            modelDownloading = null;
            downloadPct = null;
            downloadError = t.Result;
            Render();
        }));
    }

    internal void ShowToast(string msg) => Toast(msg);

    private const string SyncInfo =
        "Tokalot keeps your dictionary, snippets, styles, instructions, voice notes, word stats and settings in one small file. Put that file in a folder you already sync, " +
        "such as OneDrive, Google Drive, Dropbox or Syncthing, and point each of your devices at it. Each device reads the file and adds its own changes.\n\n" +
        "It's private. There is no Tokalot account and no Tokalot server. The file only goes where your own sync service takes it. " +
        "Recordings are never put in it, and your dictation history only if you turn on Include dictation history (the newest 1,000 dictations, as text). " +
        "A few settings stay on each device because they depend on it: the on-device model, how long recordings are kept, where the indicator sits " +
        "and starting with the computer.\n\n" +
        "API keys are left out unless you turn on Include API keys. The file isn't encrypted, so only do that if the folder is private to you. " +
        "You can stop syncing at any time; your settings stay on this device.";

    /** Optional: share dictionary, snippets, styles, instructions and voice notes between devices through one file in a synced folder. */
    private void BuildSync(StackPanel col)
    {
        var info = Ui.Button("", () => Ui.Dialog(this, SyncInfo, "Got it", cancel: null, title: "How sync works"), icon: "info", bare: true);
        info.ToolTip = "How sync works";
        System.Windows.Automation.AutomationProperties.SetName(info, "How sync works");

        async void Use(string path)
        {
            S.SyncFile = path;
            S.Save();
            await Sync.Run();
            Render();
        }

        if (S.SyncFile.Length == 0)
        {
            var create = Ui.Button("Create a sync file", () =>
            {
                var dlg = new Microsoft.Win32.SaveFileDialog { FileName = Sync.FileName, Filter = "Tokalot sync file|*.json", DefaultExt = ".json", OverwritePrompt = false };
                if (dlg.ShowDialog(this) == true) Use(dlg.FileName);
            }, filled: true);
            var existing = Ui.Button("Use an existing sync file", () =>
            {
                var dlg = new Microsoft.Win32.OpenFileDialog { Filter = "Tokalot sync file|*.json" };
                if (dlg.ShowDialog(this) == true) Use(dlg.FileName);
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
        var stop = Ui.Button("Stop syncing", () =>
        {
            if (!Ui.Dialog(this, "Stop syncing on this PC? The sync file and your settings here stay as they are.", "Stop syncing")) return;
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

    private bool busy; // a backup or restore is running

    private async void DoBackup(bool withAudio, bool withKeys)
    {
        if (busy) return;
        var dlg = new Microsoft.Win32.SaveFileDialog
        {
            FileName = $"tokalot-desktop-backup-{DateTime.Now:yyyy-MM-dd}.zip", Filter = "Zip file|*.zip", DefaultExt = ".zip",
        };
        if (dlg.ShowDialog(this) != true) return;
        busy = true;
        Toast("Backing up…");
        try
        {
            // Zipping recordings can take a while; keep the window (and Ctrl+Win) responsive.
            var s = await Task.Run(() => Backup.Write(dlg.FileName, withAudio, withKeys));
            Toast($"Backed up {s.Entries} dictations" + (s.Recordings > 0 ? $" and {s.Recordings} recordings" : ""));
        }
        catch (Exception e)
        {
            Ui.Dialog(this, "Backup failed: " + e.Message, cancel: null);
        }
        finally { busy = false; }
    }

    private async void DoRestore()
    {
        if (busy) return;
        if (!Ui.Dialog(this,
                "This replaces your current settings, dictionary, snippets and history with the backup's. API keys on this PC are kept unless the backup includes keys.",
                "Restore", title: "Restore from backup?")) return;
        var dlg = new Microsoft.Win32.OpenFileDialog { Filter = "Tokalot backup|*.zip" };
        if (dlg.ShowDialog(this) != true) return;
        busy = true;
        Toast("Restoring…");
        try
        {
            Player.Stop(false);
            var s = await Task.Run(() => Backup.Restore(dlg.FileName));
            // The theme may have changed, which rebuilds the window: finish up on the app, not on this (old) window.
            App.Current.AfterRestore($"Restored {s.Entries} dictations");
        }
        catch (Exception e)
        {
            Ui.Dialog(this, "Restore failed: " + e.Message, cancel: null);
        }
        finally { busy = false; }
    }

    // ---------- dark title bar ----------

    [DllImport("dwmapi.dll")] private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);

    private void DarkTitleBar()
    {
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            int on = C.Dark ? 1 : 0;
            DwmSetWindowAttribute(hwnd, 20, ref on, sizeof(int));
            // Windows 11: rounded corners, and a window border that matches the app instead of the system accent.
            int round = 2;
            DwmSetWindowAttribute(hwnd, 33, ref round, sizeof(int));
            var c = ((SolidColorBrush)C.Line).Color;
            int border = c.R | c.G << 8 | c.B << 16;
            DwmSetWindowAttribute(hwnd, 34, ref border, sizeof(int));
        }
        catch { }
    }
}
