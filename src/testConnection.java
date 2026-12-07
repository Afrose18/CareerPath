import java.sql.*;
public class testConnection {
    public static void main(String[] args) {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Connection con = DriverManager.getConnection(
                "jdbc:mysql://localhost:3306/careerpath_db", "root", "");
            
            System.out.println("Connected Successfully!");
            con.close();
        } catch (Exception e) {
            System.out.println("NOT Connected - Error: " + e);
        }
    }
}