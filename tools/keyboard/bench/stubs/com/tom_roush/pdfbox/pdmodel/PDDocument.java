package com.tom_roush.pdfbox.pdmodel;
public class PDDocument implements java.io.Closeable {
  public static PDDocument load(java.io.File f) throws java.io.IOException { return new PDDocument(); }
  public static PDDocument load(java.io.InputStream f) throws java.io.IOException { return new PDDocument(); }
  public int getNumberOfPages() { return 0; }
  public boolean isEncrypted() { return false; }
  public void close() {}
}
