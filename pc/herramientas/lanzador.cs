// Lanzador de "Clipbag": abre descargador.pyw con Python, sin consola.
// Para volver a crear el .exe (desde PowerShell):
//   & "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe `
//     /out:"C:\Descargador MP3\Clipbag.exe" /win32icon:"C:\Descargador MP3\icono.ico" `
//     /reference:System.Windows.Forms.dll "C:\Descargador MP3\herramientas\lanzador.cs"
using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

[assembly: System.Reflection.AssemblyTitle("Clipbag")]
[assembly: System.Reflection.AssemblyProduct("Clipbag")]
[assembly: System.Reflection.AssemblyDescription("Descarga música y videos en la mejor calidad")]
[assembly: System.Reflection.AssemblyVersion("1.1.0.0")]
[assembly: System.Reflection.AssemblyFileVersion("1.1.0.0")]

static class Lanzador
{
    const string Nombre = "Clipbag";

    [STAThread]
    static void Main()
    {
        string carpeta = AppDomain.CurrentDomain.BaseDirectory;
        string script = Path.Combine(carpeta, "descargador.pyw");
        if (!File.Exists(script))
        {
            MessageBox.Show("No encontré descargador.pyw en:\n" + carpeta, Nombre,
                            MessageBoxButtons.OK, MessageBoxIcon.Error);
            return;
        }

        // Primero el Python que viene dentro de la carpeta (python\); el de Windows, solo de respaldo.
        string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        string[] pythons = {
            Path.Combine(carpeta, @"python\pythonw.exe"),
            "pythonw.exe",
            Path.Combine(local, @"Microsoft\WindowsApps\pythonw.exe")
        };
        foreach (string python in pythons)
        {
            if (Path.IsPathRooted(python) && !File.Exists(python))
                continue;
            try
            {
                ProcessStartInfo info = new ProcessStartInfo(python, "\"" + script + "\"");
                info.WorkingDirectory = carpeta;
                info.UseShellExecute = false;
                Process.Start(info);
                return;
            }
            catch (Exception)
            {
                // probar con la siguiente ruta
            }
        }
        MessageBox.Show("Falta la carpeta \"python\" dentro de:\n" + carpeta + "\n\n" +
                        "Vuelve a copiar la carpeta completa del programa.", Nombre,
                        MessageBoxButtons.OK, MessageBoxIcon.Warning);
    }
}
