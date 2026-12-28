namespace Dsh.Link.Sample;

// Standalone, offline, ephemeral interaction surface. Title exposes only counters, never text.
internal static class Program
{
    [STAThread]
    private static void Main()
    {
        ApplicationConfiguration.Initialize();
        Application.Run(new Example(Environment.GetCommandLineArgs().Skip(1).SequenceEqual(new[]{"--local-test"})));
    }
}
internal sealed class Example : Form
{
    private int taps, turns;
    private readonly TextBox field=new(){ Bounds=new(32,250,506,42),Font=new("Microsoft YaHei UI",16),
        PlaceholderText="先点这里，再试着输入「你好」",MaxLength=128 };
    private readonly Rectangle hit=new(32,102,506,100);
    private readonly bool localTest;
    public Example(bool test)
    {
        localTest=test;
        Text="DSH Link · 练习板";
        StartPosition=FormStartPosition.CenterScreen;
        AutoScaleMode=AutoScaleMode.None;
        ClientSize=new(570,365);
        MaximizeBox=false; FormBorderStyle=FormBorderStyle.FixedSingle;
        BackColor=Color.FromArgb(242,246,254);
        DoubleBuffered=true;
        Controls.Add(field);
        field.TextChanged+=(_,_)=>RefreshTitle();
        Shown+=(_,_)=>{ActiveControl=null; RefreshTitle(); if(localTest) Activate();};
    }
    private void RefreshTitle()
    {
        Text=$"DSH Link · 练习板    点击 {taps}   滚动 {turns}   字数 {field.Text.Length}"+(localTest?"    [自动测试]":"");
        Invalidate();
    }
    protected override void OnMouseUp(MouseEventArgs e)
    {
        base.OnMouseUp(e);
        if (hit.Contains(e.Location) && e.Button==MouseButtons.Left) {taps++;RefreshTitle();}
    }
    protected override void OnMouseWheel(MouseEventArgs e)
    {
        base.OnMouseWheel(e);
        turns+=Math.Sign(e.Delta);
        RefreshTitle();
    }
    protected override void OnPaint(PaintEventArgs e)
    {
        base.OnPaint(e);
        using var font=new Font("Microsoft YaHei UI",17,FontStyle.Bold);
        using var small=new Font("Microsoft YaHei UI",11);
        using var fill=new SolidBrush(Color.FromArgb(42,83,203));
        e.Graphics.DrawString("DSH Link    /    练习板",font,Brushes.MidnightBlue,30,21);
        e.Graphics.DrawString("只在这个窗口试用。关闭后内容清空。",small,Brushes.DimGray,30,62);
        e.Graphics.FillRectangle(fill,hit);
        TextRenderer.DrawText(e.Graphics,$"点我试试    ·    已点 {taps} 次",font,hit,Color.White,
            TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter);
        e.Graphics.DrawString($"滚动计数    {turns}",small,Brushes.MidnightBlue,30,213);
        e.Graphics.DrawString($"已输入 {field.Text.Length} 个字符    ·    不要输入密码或个人信息",small,Brushes.DimGray,30,309);
    }
}
