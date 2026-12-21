param([string[]]$Shortcuts)

$source = @"
using System;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

public static class ShortcutAumid
{
    [ComImport, Guid("00021401-0000-0000-C000-000000000046")]
    private class ShellLink {}

    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct PropertyKey
    {
        public Guid FormatId;
        public uint PropertyId;
    }

    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct PropVariant
    {
        public ushort VarType;
        public ushort Reserved1;
        public ushort Reserved2;
        public ushort Reserved3;
        public IntPtr Value;
        public IntPtr Value2;
    }

    [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99")]
    private interface IPropertyStore
    {
        [PreserveSig]
        int GetCount(out uint propertyCount);
        [PreserveSig]
        int GetAt(uint propertyIndex, out PropertyKey key);
        [PreserveSig]
        int GetValue(ref PropertyKey key, out PropVariant value);
        [PreserveSig]
        int SetValue(ref PropertyKey key, ref PropVariant value);
        [PreserveSig]
        int Commit();
    }

    public static void Set(string path, string appUserModelId)
    {
        object link = new ShellLink();
        try
        {
            ((IPersistFile)link).Load(path, 0);
            var key = new PropertyKey { FormatId = new Guid("9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3"), PropertyId = 5 };
            var value = new PropVariant { VarType = 31, Value = Marshal.StringToCoTaskMemUni(appUserModelId) };
            try
            {
                var store = (IPropertyStore)link;
                int hr = store.SetValue(ref key, ref value);
                if (hr != 0) Marshal.ThrowExceptionForHR(hr);
                hr = store.Commit();
                if (hr != 0) Marshal.ThrowExceptionForHR(hr);
            }
            finally
            {
                Marshal.FreeCoTaskMem(value.Value);
            }
            ((IPersistFile)link).Save(path, true);
        }
        finally
        {
            Marshal.FinalReleaseComObject(link);
        }
    }
}
"@

Add-Type -TypeDefinition $source
foreach ($shortcut in $Shortcuts) {
    if ($shortcut -and (Test-Path -LiteralPath $shortcut)) {
        [ShortcutAumid]::Set($shortcut, 'org.viptv.app')
    }
}
