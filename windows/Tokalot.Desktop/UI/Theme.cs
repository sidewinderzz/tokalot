using System;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using Microsoft.Win32;

namespace Tokalot.Desktop.UI;

/** Palette (light/dark, same as the Android app) and small builders for a consistent look. */
public static class C
{
    public static bool Dark { get; private set; }
    public static Brush Bg = null!, Card = null!, Text = null!, Sub = null!, Line = null!, Pill = null!,
        NavActive = null!, Field = null!, Good = null!, Warn = null!, Link = null!, Hover = null!;
    public static readonly Brush Amber = Freeze(Color.FromRgb(0xF2, 0xA9, 0x3B));

    public static void Apply(string mode)
    {
        Dark = mode switch { "dark" => true, "light" => false, _ => SystemIsDark() };
        if (Dark)
        {
            Bg = Hex("#0E0E10"); Card = Hex("#1C1C1E"); Text = Hex("#F2F2F7"); Sub = Hex("#98989F"); Line = Hex("#2C2C2E");
            Pill = Hex("#3A3A3C"); NavActive = Hex("#2C2C2E"); Field = Hex("#2C2C2E"); Good = Hex("#66BB6A");
            Warn = Hex("#FFB74D"); Link = Hex("#6EA8FE"); Hover = Hex("#26FFFFFF");
        }
        else
        {
            Bg = Hex("#EFEFF1"); Card = Hex("#FFFFFF"); Text = Hex("#1C1C1E"); Sub = Hex("#8E8E93"); Line = Hex("#E4E4E7");
            Pill = Hex("#CDCDD2"); NavActive = Hex("#DEDEE2"); Field = Hex("#F4F4F6"); Good = Hex("#2E7D32");
            Warn = Hex("#B26A00"); Link = Hex("#2F6FDB"); Hover = Hex("#14000000");
        }
    }

    private static bool SystemIsDark()
    {
        try
        {
            using var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            return k?.GetValue("AppsUseLightTheme") is int v && v == 0;
        }
        catch { return false; }
    }

    public static SolidColorBrush Hex(string hex) => Freeze((Color)ColorConverter.ConvertFromString(hex));
    public static SolidColorBrush Argb(uint argb) =>
        Freeze(Color.FromArgb((byte)(argb >> 24), (byte)(argb >> 16), (byte)(argb >> 8), (byte)argb));
    private static SolidColorBrush Freeze(Color c) { var b = new SolidColorBrush(c); b.Freeze(); return b; }
    private static SolidColorBrush Freeze(SolidColorBrush b) { b.Freeze(); return b; }

    public static readonly FontFamily Serif = new(new Uri("pack://application:,,,/"), "./Assets/#EB Garamond");
    public static readonly FontFamily Sans = new("Segoe UI Variable Text, Segoe UI");
}

public static class Ui
{
    /**
     * Pill shape with straight sides (like Android's rounded(…, 100)). WPF turns an oversized
     * CornerRadius into an ellipse, so the radius follows the actual height instead.
     */
    public static T Stadium<T>(T b) where T : Border
    {
        b.SizeChanged += (_, e) => b.CornerRadius = new CornerRadius(e.NewSize.Height / 2);
        return b;
    }

    /**
     * Makes a hand-built control reachable with Tab and usable with Enter or Space, with a focus ring
     * (shown only for keyboard focus) and a name for screen readers.
     */
    public static T Keys<T>(T e, Action act, string? name = null) where T : FrameworkElement
    {
        var ring = new FrameworkElementFactory(typeof(System.Windows.Shapes.Rectangle));
        ring.SetValue(System.Windows.Shapes.Shape.StrokeProperty, C.Link);
        ring.SetValue(System.Windows.Shapes.Shape.StrokeThicknessProperty, 2.0);
        ring.SetValue(System.Windows.Shapes.Rectangle.RadiusXProperty, 12.0);
        ring.SetValue(System.Windows.Shapes.Rectangle.RadiusYProperty, 12.0);
        ring.SetValue(FrameworkElement.MarginProperty, new Thickness(-3));
        var style = new Style();
        style.Setters.Add(new Setter(Control.TemplateProperty, new ControlTemplate { VisualTree = ring }));
        e.Focusable = true;
        e.FocusVisualStyle = style;
        if (!string.IsNullOrEmpty(name)) AutomationProperties.SetName(e, name);
        e.KeyDown += (_, k) => { if (k.Key is Key.Enter or Key.Space) { k.Handled = true; act(); } };
        return e;
    }

    /**
     * A small modal in the app's own style (the stock message box is white and square).
     * Returns true for the main button. cancel: null shows a single button. input: a box under the message, which
     * gets the focus and takes Enter for the main button. extra: anything else, under the message (the tag picker).
     */
    public static bool Dialog(Window? owner, string message, string ok = "OK", string? cancel = "Cancel", string? title = null, (Border Box, TextBox Input)? input = null, FrameworkElement? extra = null)
    {
        var result = false;
        var w = new Window
        {
            WindowStyle = WindowStyle.None, AllowsTransparency = true, Background = Brushes.Transparent, ShowInTaskbar = false,
            SizeToContent = SizeToContent.WidthAndHeight, ResizeMode = ResizeMode.NoResize, Title = "Tokalot",
            WindowStartupLocation = WindowStartupLocation.CenterScreen,
        };
        if (owner is { IsVisible: true }) { w.Owner = owner; w.WindowStartupLocation = WindowStartupLocation.CenterOwner; }
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 20, 0, 0) };
        if (cancel != null)
        {
            var c = Button(cancel, () => w.Close());
            c.Margin = new Thickness(0, 0, 8, 0);
            buttons.Children.Add(c);
        }
        var main = Button(ok, () => { result = true; w.Close(); }, filled: true);
        buttons.Children.Add(main);
        var body = new StackPanel();
        if (title != null)
        {
            var h = Heading(title, 26);
            h.Margin = new Thickness(0, 0, 0, 8);
            body.Children.Add(h);
        }
        if (message.Length > 0) body.Children.Add(Text(message, 15));
        if (extra != null) body.Children.Add(extra);
        if (input is { } inp)
        {
            var (box, tb) = inp;
            box.Margin = new Thickness(0, 14, 0, 0);
            body.Children.Add(box);
            tb.PreviewKeyDown += (_, e) => { if (e.Key == Key.Enter) { e.Handled = true; result = true; w.Close(); } };
        }
        body.Children.Add(buttons);
        w.Content = new Border
        {
            Background = C.Card, BorderBrush = C.Pill, BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(22),
            Padding = new Thickness(24, 22, 24, 20), Margin = new Thickness(18), MinWidth = 300, MaxWidth = 440, Child = body,
            Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 18, ShadowDepth = 3, Opacity = 0.35 },
        };
        w.KeyDown += (_, e) => { if (e.Key == Key.Escape) w.Close(); };
        w.Loaded += (_, _) => { if (input is { } f) { f.Input.Focus(); f.Input.SelectAll(); } else main.Focus(); };
        w.ShowDialog();
        return result;
    }

    public static TextBlock Text(string s, double size = 15, Brush? color = null, bool bold = false) => new()
    {
        Text = s, FontSize = size, Foreground = color ?? C.Text, FontFamily = C.Sans,
        FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal, TextWrapping = TextWrapping.Wrap,
        LineHeight = size * 1.4,
    };

    public static TextBlock Heading(string s, double size = 40) => new()
    {
        Text = s, FontSize = size, Foreground = C.Text, FontFamily = C.Serif, TextWrapping = TextWrapping.Wrap,
    };

    public static TextBlock Label(string s) => new()
    {
        Text = s.ToUpperInvariant(), FontSize = 11.5, Foreground = C.Sub, FontFamily = C.Sans,
        FontWeight = FontWeights.SemiBold, Margin = new Thickness(4, 26, 0, 8),
    };

    public static Border Card(UIElement? child = null, double pad = 0) => new()
    {
        Background = C.Card, CornerRadius = new CornerRadius(28), Padding = new Thickness(pad), Child = child,
    };

    public static StackPanel Stack(params UIElement[] children)
    {
        var p = new StackPanel();
        foreach (var c in children) p.Children.Add(c);
        return p;
    }

    public static StackPanel Row(params UIElement[] children)
    {
        var p = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        foreach (var c in children) p.Children.Add(c);
        return p;
    }

    public static Border Divider() => new() { Height = 1, Background = C.Line };

    /** Rounded pill button (outlined, or filled for primary actions; [bare]: just the icon, no outline). */
    public static Border Button(string label, Action onClick, bool filled = false, string? icon = null, bool bare = false)
    {
        var fg = filled ? C.Card : bare ? C.Sub : C.Text;
        var content = new StackPanel { Orientation = Orientation.Horizontal };
        if (icon != null)
        {
            var ic = Icons.Get(icon, 18, fg);
            ic.Margin = new Thickness(0, 0, label.Length > 0 ? 8 : 0, 0);
            content.Children.Add(ic);
        }
        if (label.Length > 0)
            content.Children.Add(new TextBlock { Text = label, FontSize = 14.5, Foreground = fg, FontFamily = C.Sans, VerticalAlignment = VerticalAlignment.Center });
        var b = Stadium(new Border
        {
            Background = filled ? C.Text : bare ? Brushes.Transparent : C.Card,
            BorderBrush = filled ? C.Text : C.Pill,
            BorderThickness = new Thickness(bare ? 0 : 1),
            Padding = label.Length > 0 ? new Thickness(18, 9, 18, 9) : new Thickness(11, 9, 11, 9),
            MinWidth = label.Length > 0 ? 0 : 38,
            Child = content,
            Cursor = Cursors.Hand,
            HorizontalAlignment = HorizontalAlignment.Left,
        });
        content.HorizontalAlignment = HorizontalAlignment.Center;
        var normal = b.Background;
        b.MouseEnter += (_, _) => b.Opacity = 0.82;
        b.MouseLeave += (_, _) => b.Opacity = 1;
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; onClick(); };
        return Keys(b, onClick, label.Length > 0 ? label : icon);
    }

    /** A Dialog with a one-line box: what was typed, or null if it was cancelled. */
    public static string? Prompt(Window? owner, string title, string message, string value, string ok = "Save")
    {
        var box = Field(value);
        return Dialog(owner, message, ok, title: title, input: box) ? box.Input.Text : null;
    }

    /** Text field inside a rounded box. */
    public static (Border Box, TextBox Input) Field(string value = "", string hint = "", bool multiLine = false)
    {
        var tb = new TextBox
        {
            Text = value, FontSize = 15, FontFamily = C.Sans, Foreground = C.Text, Background = Brushes.Transparent,
            BorderThickness = new Thickness(0), CaretBrush = C.Text, AcceptsReturn = multiLine,
            TextWrapping = multiLine ? TextWrapping.Wrap : TextWrapping.NoWrap, MinHeight = multiLine ? 64 : 0,
            VerticalContentAlignment = multiLine ? VerticalAlignment.Top : VerticalAlignment.Center,
        };
        return (Wrap(tb, hint), tb);
    }

    public static (Border Box, PasswordBox Input) Secret(string value, string hint)
    {
        var pb = new PasswordBox
        {
            Password = value, FontSize = 15, Foreground = C.Text, Background = Brushes.Transparent,
            BorderThickness = new Thickness(0), CaretBrush = C.Text,
        };
        return (Wrap(pb, hint), pb);
    }

    private static Border Wrap(Control input, string hint)
    {
        var placeholder = new TextBlock
        {
            Text = hint, Foreground = C.Sub, FontSize = 15, FontFamily = C.Sans, IsHitTestVisible = false,
            Margin = new Thickness(2, 0, 0, 0), VerticalAlignment = VerticalAlignment.Top,
        };
        void Sync()
        {
            var empty = input is TextBox t ? t.Text.Length == 0 : ((PasswordBox)input).Password.Length == 0;
            placeholder.Visibility = empty ? Visibility.Visible : Visibility.Collapsed;
        }
        if (input is TextBox tb) tb.TextChanged += (_, _) => Sync(); else ((PasswordBox)input).PasswordChanged += (_, _) => Sync();
        Sync();
        var grid = new Grid();
        grid.Children.Add(input);
        grid.Children.Add(placeholder);
        return new Border { Background = C.Field, CornerRadius = new CornerRadius(14), Padding = new Thickness(14, 11, 14, 11), Child = grid };
    }

    /** iOS-style on/off switch. */
    public static Border Switch(bool on, Action<bool> changed)
    {
        var knob = new Border { Width = 18, Height = 18, CornerRadius = new CornerRadius(9), Background = Brushes.White };
        var track = new Border { Width = 40, Height = 24, CornerRadius = new CornerRadius(12), Padding = new Thickness(3), Child = knob, Cursor = Cursors.Hand };
        // Same look as Android: the accent colour (amber by default) with a dark knob on light accents.
        uint accent = Tokalot.Desktop.Core.Settings.Current.Accent;
        Brush onTrack = !C.Dark && accent == 0xFFFFFFFF ? C.Text : C.Argb(accent);
        uint shown = !C.Dark && accent == 0xFFFFFFFF ? 0xFF1C1C1E : accent;
        double lum = (0.299 * ((shown >> 16) & 0xFF) + 0.587 * ((shown >> 8) & 0xFF) + 0.114 * (shown & 0xFF)) / 255.0;
        Brush onKnob = lum > 0.6 ? C.Hex("#1C1C1E") : Brushes.White;
        void Paint()
        {
            track.Background = on ? onTrack : C.Pill;
            knob.Background = on ? onKnob : Brushes.White;
            knob.HorizontalAlignment = on ? HorizontalAlignment.Right : HorizontalAlignment.Left;
        }
        Paint();
        void Toggle() { on = !on; Paint(); changed(on); }
        track.MouseLeftButtonUp += (_, e) => { e.Handled = true; Toggle(); };
        return Keys(track, Toggle);
    }

    private const int OneLine = 70;
    private static readonly System.Collections.Generic.HashSet<string> OpenRows = new();

    /** Title + subtitle on the left, a control on the right. */
    public static Grid SettingRow(string title, string sub, UIElement right)
    {
        var g = new Grid { Margin = new Thickness(20, 14, 18, 14) };
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var texts = Stack(Text(title, 15));
        if (sub.Length > OneLine)
        {
            // Long descriptions show one line; the small arrow opens the rest (same as Android).
            var line = Text(sub, 13, C.Sub);
            var arrow = new TextBlock { Text = "▾", FontSize = 14, Foreground = C.Sub, Padding = new Thickness(10, 0, 6, 4), Cursor = Cursors.Hand, VerticalAlignment = VerticalAlignment.Top };
            void Show()
            {
                bool open = OpenRows.Contains(title);
                line.TextWrapping = open ? TextWrapping.Wrap : TextWrapping.NoWrap;
                line.TextTrimming = open ? TextTrimming.None : TextTrimming.CharacterEllipsis;
                arrow.Text = open ? "▴" : "▾";
            }
            void Flip() { if (!OpenRows.Remove(title)) OpenRows.Add(title); Show(); }
            Show();
            arrow.MouseLeftButtonUp += (_, e) => { e.Handled = true; Flip(); };
            Keys(arrow, Flip, "More about " + title);
            var subRow = new Grid();
            subRow.ColumnDefinitions.Add(new ColumnDefinition());
            subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            subRow.Children.Add(line);
            Grid.SetColumn(arrow, 1);
            subRow.Children.Add(arrow);
            texts.Children.Add(subRow);
        }
        else if (sub.Length > 0) texts.Children.Add(Text(sub, 13, C.Sub));
        g.Children.Add(texts);
        if (right is FrameworkElement fe)
        {
            fe.VerticalAlignment = VerticalAlignment.Center;
            fe.Margin = new Thickness(16, 0, 0, 0);
            if (string.IsNullOrEmpty(AutomationProperties.GetName(fe))) AutomationProperties.SetName(fe, title);
        }
        Grid.SetColumn(right, 1);
        g.Children.Add(right);
        return g;
    }

    /** Round selection dot + title/subtitle, for picking one option. */
    public static Border Choice(string title, string sub, bool selected, Action onPick)
    {
        var dot = new Border
        {
            Width = 20, Height = 20, CornerRadius = new CornerRadius(10),
            Background = selected ? C.Text : C.Card, BorderBrush = C.Pill, BorderThickness = new Thickness(selected ? 0 : 2),
            VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 2, 14, 0),
        };
        var texts = Stack(Text(title, 15, bold: selected));
        if (sub.Length > 0) texts.Children.Add(Text(sub, 13, C.Sub));
        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.Children.Add(dot);
        Grid.SetColumn(texts, 1);
        g.Children.Add(texts);
        var b = new Border { Padding = new Thickness(20, 14, 20, 14), Child = g, Background = Brushes.Transparent, Cursor = Cursors.Hand };
        b.MouseEnter += (_, _) => b.Background = C.Hover;
        b.MouseLeave += (_, _) => b.Background = Brushes.Transparent;
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; onPick(); };
        return Keys(b, onPick, title);
    }

    /** A row that opens something: title, optional line under it, and a chevron. Goes in a [List]. */
    public static Border LinkRow(string title, string sub, Action onClick)
    {
        var texts = Stack(Text(title, 15));
        if (sub.Length > 0) texts.Children.Add(Text(sub, 13, C.Sub));
        var chevron = Text("›", 18, C.Sub);
        chevron.VerticalAlignment = VerticalAlignment.Center;
        chevron.Margin = new Thickness(16, 0, 0, 0);
        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.Children.Add(texts);
        Grid.SetColumn(chevron, 1);
        g.Children.Add(chevron);
        var b = new Border { Padding = new Thickness(20, 12, 20, 12), Child = g, Background = Brushes.Transparent, Cursor = Cursors.Hand };
        b.MouseEnter += (_, _) => b.Background = C.Hover;
        b.MouseLeave += (_, _) => b.Background = Brushes.Transparent;
        b.MouseLeftButtonUp += (_, e) => { e.Handled = true; onClick(); };
        return Keys(b, onClick, title);
    }

    /** A card whose children are separated by thin lines. */
    public static Border List(params UIElement[] rows)
    {
        var s = new StackPanel();
        for (int i = 0; i < rows.Length; i++)
        {
            if (i > 0) s.Children.Add(Divider());
            s.Children.Add(rows[i]);
        }
        return Card(s);
    }

    /** Slim rounded scroll bar in the theme's colors, with no arrows or track (the stock one is wide and white). */
    public static Style ScrollBarStyle()
    {
        var thumb = ((SolidColorBrush)C.Pill).Color.ToString();
        return (Style)XamlReader.Parse($@"
<Style xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' TargetType='ScrollBar'>
  <Setter Property='Width' Value='10'/>
  <Setter Property='MinWidth' Value='10'/>
  <Setter Property='Background' Value='Transparent'/>
  <Setter Property='Template'>
    <Setter.Value>
      <ControlTemplate TargetType='ScrollBar'>
        <Grid Background='Transparent'>
          <Track x:Name='PART_Track' IsDirectionReversed='True'>
            <Track.DecreaseRepeatButton><RepeatButton Command='ScrollBar.PageUpCommand' Opacity='0' Focusable='False'/></Track.DecreaseRepeatButton>
            <Track.IncreaseRepeatButton><RepeatButton Command='ScrollBar.PageDownCommand' Opacity='0' Focusable='False'/></Track.IncreaseRepeatButton>
            <Track.Thumb>
              <Thumb>
                <Thumb.Template>
                  <ControlTemplate TargetType='Thumb'>
                    <Border Background='{thumb}' CornerRadius='3' Margin='2'/>
                  </ControlTemplate>
                </Thumb.Template>
              </Thumb>
            </Track.Thumb>
          </Track>
        </Grid>
        <ControlTemplate.Triggers>
          <Trigger Property='Orientation' Value='Horizontal'>
            <Setter TargetName='PART_Track' Property='IsDirectionReversed' Value='False'/>
          </Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate>
    </Setter.Value>
  </Setter>
  <Style.Triggers>
    <Trigger Property='Orientation' Value='Horizontal'>
      <Setter Property='Width' Value='Auto'/>
      <Setter Property='MinWidth' Value='0'/>
      <Setter Property='Height' Value='10'/>
      <Setter Property='MinHeight' Value='10'/>
    </Trigger>
  </Style.Triggers>
</Style>");
    }

    /** A slim seek bar: a thin rounded track, the played part in [fill], and a round thumb that grows under the pointer. */
    public static Style SliderStyle(Brush fill)
    {
        string Hex(Brush b) => ((SolidColorBrush)b).Color.ToString();
        string accent = Hex(fill), track = Hex(C.Pill);
        string Part(string command, string color) => $@"
            <RepeatButton Command='{command}' Focusable='False' IsTabStop='False'>
              <RepeatButton.Template>
                <ControlTemplate TargetType='RepeatButton'>
                  <Grid Background='Transparent'><Border Height='4' CornerRadius='2' Background='{color}' VerticalAlignment='Center'/></Grid>
                </ControlTemplate>
              </RepeatButton.Template>
            </RepeatButton>";
        return (Style)XamlReader.Parse($@"
<Style xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' TargetType='Slider'>
  <Setter Property='MinHeight' Value='20'/>
  <Setter Property='Template'>
    <Setter.Value>
      <ControlTemplate TargetType='Slider'>
        <Grid Background='Transparent'>
          <Track x:Name='PART_Track'>
            <Track.DecreaseRepeatButton>{Part("{x:Static Slider.DecreaseLarge}", accent)}</Track.DecreaseRepeatButton>
            <Track.IncreaseRepeatButton>{Part("{x:Static Slider.IncreaseLarge}", track)}</Track.IncreaseRepeatButton>
            <Track.Thumb>
              <Thumb Focusable='False'>
                <Thumb.Template>
                  <ControlTemplate TargetType='Thumb'>
                    <Grid Width='14' Height='14' Background='Transparent'>
                      <Ellipse x:Name='dot' Width='12' Height='12' Fill='{accent}'/>
                    </Grid>
                    <ControlTemplate.Triggers>
                      <Trigger Property='IsMouseOver' Value='True'><Setter TargetName='dot' Property='Width' Value='14'/><Setter TargetName='dot' Property='Height' Value='14'/></Trigger>
                      <Trigger Property='IsDragging' Value='True'><Setter TargetName='dot' Property='Width' Value='14'/><Setter TargetName='dot' Property='Height' Value='14'/></Trigger>
                    </ControlTemplate.Triggers>
                  </ControlTemplate>
                </Thumb.Template>
              </Thumb>
            </Track.Thumb>
          </Track>
        </Grid>
      </ControlTemplate>
    </Setter.Value>
  </Setter>
</Style>");
    }

    /** Pop-up menus as rounded cards in the theme's colors (the stock ones are grey and square). Goes in the app's resources. */
    public static ResourceDictionary MenuStyles()
    {
        string Hex(Brush b) => ((SolidColorBrush)b).Color.ToString();
        string card = Hex(C.Card), line = Hex(C.Pill), text = Hex(C.Text), hover = Hex(C.Hover);
        return (ResourceDictionary)XamlReader.Parse($@"
<ResourceDictionary xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml'>
  <Style TargetType='ContextMenu'>
    <Setter Property='Foreground' Value='{text}'/>
    <Setter Property='FontFamily' Value='Segoe UI Variable Text, Segoe UI'/>
    <Setter Property='FontSize' Value='14'/>
    <Setter Property='Template'>
      <Setter.Value>
        <ControlTemplate TargetType='ContextMenu'>
          <Border Background='{card}' BorderBrush='{line}' BorderThickness='1' CornerRadius='12' Padding='5' Margin='10' SnapsToDevicePixels='True'>
            <Border.Effect><DropShadowEffect BlurRadius='14' ShadowDepth='3' Opacity='0.3'/></Border.Effect>
            <StackPanel IsItemsHost='True'/>
          </Border>
        </ControlTemplate>
      </Setter.Value>
    </Setter>
  </Style>
  <Style TargetType='ToolTip'>
    <Setter Property='Foreground' Value='{text}'/>
    <Setter Property='FontFamily' Value='Segoe UI Variable Text, Segoe UI'/>
    <Setter Property='FontSize' Value='12.5'/>
    <Setter Property='Template'>
      <Setter.Value>
        <ControlTemplate TargetType='ToolTip'>
          <Border Background='{card}' BorderBrush='{line}' BorderThickness='1' CornerRadius='8' Padding='9,5,9,6'>
            <ContentPresenter/>
          </Border>
        </ControlTemplate>
      </Setter.Value>
    </Setter>
  </Style>
  <Style TargetType='MenuItem'>
    <Setter Property='Foreground' Value='{text}'/>
    <Setter Property='Template'>
      <Setter.Value>
        <ControlTemplate TargetType='MenuItem'>
          <Border x:Name='b' Background='Transparent' CornerRadius='8' Padding='12,7,14,7' MinWidth='150'>
            <DockPanel>
              <Path x:Name='check' DockPanel.Dock='Right' Data='M0.5,4.5 L4,8 L10.5,0.5' Stroke='{text}' StrokeThickness='1.5' Width='11' Height='9' Margin='16,0,0,0' VerticalAlignment='Center' Visibility='Collapsed'/>
              <ContentPresenter ContentSource='Header' VerticalAlignment='Center'/>
            </DockPanel>
          </Border>
          <ControlTemplate.Triggers>
            <Trigger Property='IsHighlighted' Value='True'><Setter TargetName='b' Property='Background' Value='{hover}'/></Trigger>
            <Trigger Property='IsChecked' Value='True'><Setter TargetName='check' Property='Visibility' Value='Visible'/></Trigger>
          </ControlTemplate.Triggers>
        </ControlTemplate>
      </Setter.Value>
    </Setter>
  </Style>
</ResourceDictionary>");
    }

    public static string Money(double v) => v == 0 ? "$0" : v < 0.01 ? "<$0.01" : $"${v:0.00}";

    public static string Compact(long n) => n >= 1_000_000 ? $"{n / 1e6:0.0}M" : n >= 10_000 ? $"{n / 1000}K" : n >= 1000 ? $"{n / 1e3:0.0}K" : n.ToString();
}
